package cl.emporio.web;

import cl.emporio.controller.Forms;
import cl.emporio.model.AppUser;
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
import cl.emporio.service.InventoryService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Base común de las pruebas web: arranca el contexto completo con H2 (perfil {@code test}),
 * deja MockMvc listo y entrega utilidades para crear datos propios sin depender de datos
 * preexistentes. La limpieza corre antes de cada prueba con una transacción explícita.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class WebTestSupport {

    /** Clave compartida por las cuentas de prueba creadas en cada clase. */
    protected static final String CLAVE_PRUEBA = "Clave-De-Prueba-123";

    @Autowired protected MockMvc mvc;
    @Autowired protected InventoryService inventory;
    @Autowired protected BusinessClock clock;
    @Autowired protected ProductRepository products;
    @Autowired protected LotRepository lots;
    @Autowired protected LocationRepository locations;
    @Autowired protected SupplierRepository suppliers;
    @Autowired protected SaleRepository sales;
    @Autowired protected SaleLineRepository saleLines;
    @Autowired protected MovementRepository movements;
    @Autowired protected UserRepository users;
    @Autowired protected PasswordEncoder passwords;
    @Autowired protected PlatformTransactionManager transactions;

    @BeforeEach
    void limpiarDatosDePrueba() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            movements.deleteAllInBatch();
            saleLines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });
    }

    protected Product producto(String sku, String nombre, String unidad, String minimo, String precio) {
        Forms.ProductForm form = new Forms.ProductForm();
        form.sku = sku;
        form.name = nombre;
        form.category = "Frutos secos";
        form.unit = unidad;
        form.minimumStock = new BigDecimal(minimo);
        form.salePrice = new BigDecimal(precio);
        return inventory.saveProduct(null, form);
    }

    protected Location ubicacion(String nombre) {
        Forms.LocationForm form = new Forms.LocationForm();
        form.name = nombre;
        form.description = "Lugar de prueba";
        return inventory.saveLocation(null, form);
    }

    protected Lot recibir(Product producto, Location ubicacion, String codigo, String cantidad, LocalDate vence) {
        Forms.ReceiptForm form = new Forms.ReceiptForm();
        form.productId = producto.id;
        form.locationId = ubicacion.id;
        form.code = codigo;
        form.quantity = new BigDecimal(cantidad);
        form.unitCost = new BigDecimal("500");
        form.receivedOn = clock.today();
        form.expiresOn = vence;
        form.quality = "APTO";
        form.reason = "Recepción de prueba";
        return inventory.receive(form, "pruebas-web");
    }

    protected Sale vender(Location ubicacion, Product producto, String cantidad) {
        return inventory.sell(ubicacion.id,
            List.of(new InventoryService.SaleItem(producto.id, new BigDecimal(cantidad))),
            "EFECTIVO", "pruebas-web");
    }

    /** Crea (o recrea) una cuenta con una clave conocida para probar el login real. */
    protected AppUser usuario(String nombre, String clave, String rol, boolean habilitado) {
        users.findByUsernameIgnoreCase(nombre).ifPresent(users::delete);
        AppUser user = new AppUser();
        user.username = nombre;
        user.displayName = "Usuario " + nombre;
        user.role = rol;
        user.enabled = habilitado;
        user.passwordHash = passwords.encode(clave);
        return users.save(user);
    }
}
