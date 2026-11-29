package cl.emporio;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.repository.UserRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Concurrencia: bloqueo ordenado y stock nunca negativo")
class ConcurrencyTest {

    private static final LocalDate HOY = LocalDate.of(2026, 1, 15);

    @Mock ProductRepository products;
    @Mock LotRepository lots;
    @Mock LocationRepository locations;
    @Mock SupplierRepository suppliers;
    @Mock SaleRepository sales;
    @Mock SaleLineRepository lines;
    @Mock MovementRepository movements;
    @Mock UserRepository users;
    @Mock PasswordEncoder passwords;
    @Mock BusinessClock clock;
    @Mock EntityManager em;
    @Mock cl.emporio.service.metricas.MetricasInventario metricas;

    private InventoryService inventory;
    private Location sala;

    @BeforeEach
    void crearServicio() {
        inventory = new InventoryService(products, lots, locations, suppliers, sales, lines, movements,
                users, passwords, clock, em, metricas);
        sala = new Location();
        sala.id = 1L;
        sala.name = "Sala";
        sala.description = "Sala de venta";
    }

    @Test
    @DisplayName("Bloquea una vez por producto y en orden ascendente de id, sin importar el orden de la venta")
    void bloqueaCadaProductoUnaVezYEnOrdenAscendenteDeId() {
        Product veinte = producto(20, "Veinte", "1000");
        Product cinco = producto(5, "Cinco", "1000");
        Lot loteVeinte = lote(200, veinte, "2");
        Lot loteCinco = lote(50, cinco, "2");
        when(products.lockById(5L)).thenReturn(Optional.of(cinco));
        when(products.lockById(20L)).thenReturn(Optional.of(veinte));
        when(lots.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of(loteCinco));
        when(lots.findByProductIdOrderByIdAsc(20L)).thenReturn(List.of(loteVeinte));
        when(locations.existsById(1L)).thenReturn(true);
        when(clock.today()).thenReturn(HOY);
        when(clock.now()).thenReturn(LocalDateTime.of(2026, 1, 15, 10, 0));
        when(sales.save(any(Sale.class))).thenAnswer(invocation -> {
            Sale venta = invocation.getArgument(0);
            venta.id = 99L;
            return venta;
        });

        Sale venta = inventory.sell(new SellCommand(1L, List.of(
                new SaleLineInput(20L, new BigDecimal("1")),
                new SaleLineInput(5L, new BigDecimal("1")),
                new SaleLineInput(5L, new BigDecimal("1"))), "EFECTIVO", "cajera"));

        assertThat(venta.total).isEqualByComparingTo("3000");
        assertThat(loteCinco.quantity).isEqualByComparingTo("0");
        assertThat(loteVeinte.quantity).isEqualByComparingTo("1");

        InOrder orden = inOrder(products);
        orden.verify(products).lockById(5L);
        orden.verify(products).lockById(20L);
        verify(products, times(2)).lockById(anyLong());
    }

    @Test
    @DisplayName("Dos ventas por el mismo stock dejan como máximo cero, nunca una cantidad negativa")
    void dosVentasPorElMismoStockNoDejanCantidadNegativa() {
        Product unico = producto(7, "Único", "1000");
        Lot lote = lote(70, unico, "1");
        when(products.lockById(7L)).thenReturn(Optional.of(unico));
        when(lots.findByProductIdOrderByIdAsc(7L)).thenReturn(List.of(lote));
        when(locations.existsById(1L)).thenReturn(true);
        when(clock.today()).thenReturn(HOY);
        when(clock.now()).thenReturn(LocalDateTime.of(2026, 1, 15, 10, 0));

        Sale primera = inventory.sell(new SellCommand(1L,
                List.of(new SaleLineInput(7L, BigDecimal.ONE)), "EFECTIVO", "cajera"));
        assertThat(primera.total).isEqualByComparingTo("1000");
        assertThat(lote.quantity).isEqualByComparingTo("0");

        assertThatThrownBy(() -> inventory.sell(new SellCommand(1L,
                List.of(new SaleLineInput(7L, BigDecimal.ONE)), "EFECTIVO", "cajera")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Stock insuficiente");
        assertThat(lote.quantity.signum()).isZero();
    }

    private Product producto(long id, String nombre, String precio) {
        Product producto = new Product();
        producto.id = id;
        producto.name = nombre;
        producto.sku = "SKU-" + id;
        producto.category = "Frutos secos";
        producto.unit = "kg";
        producto.minimumStock = BigDecimal.ZERO;
        producto.salePrice = new BigDecimal(precio);
        producto.active = true;
        return producto;
    }

    private Lot lote(long id, Product producto, String cantidad) {
        Lot lote = new Lot();
        lote.id = id;
        lote.product = producto;
        lote.location = sala;
        lote.code = "LOTE-" + id;
        lote.quantity = new BigDecimal(cantidad);
        lote.unitCost = new BigDecimal("500");
        lote.receivedOn = HOY;
        lote.expiresOn = null;
        lote.quality = "APTO";
        return lote;
    }
}
