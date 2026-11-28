package cl.emporio;

import cl.emporio.model.Location;
import cl.emporio.model.Product;
import cl.emporio.model.Supplier;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.repository.UserRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryQueries;
import cl.emporio.service.InventoryService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;

/**
 * Base de las pruebas de dominio: contexto Spring real sobre H2 y datos limpios
 * antes de cada test. El test corre dentro de una transacción que se revierte,
 * salvo los casos que verifican rollback y usan {@code NOT_SUPPORTED}.
 */
@SpringBootTest
@Transactional
abstract class DomainTestSupport {

    @Autowired protected InventoryService inventory;
    @Autowired protected InventoryQueries queries;
    @Autowired protected ProductRepository products;
    @Autowired protected LotRepository lots;
    @Autowired protected LocationRepository locations;
    @Autowired protected SupplierRepository suppliers;
    @Autowired protected SaleRepository sales;
    @Autowired protected SaleLineRepository lines;
    @Autowired protected MovementRepository movements;
    @Autowired protected UserRepository users;
    @Autowired protected PasswordEncoder passwords;
    @Autowired protected BusinessClock clock;
    @Autowired protected PlatformTransactionManager tm;

    protected Factory factory;
    protected Product product;
    protected Location front;
    protected Location back;
    protected Supplier supplier;
    protected LocalDate hoy;

    @BeforeEach
    void prepararBaseDeDatos() {
        TransactionTemplate limpieza = new TransactionTemplate(tm);
        limpieza.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        limpieza.executeWithoutResult(status -> {
            movements.deleteAllInBatch();
            lines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });
        factory = new Factory(inventory, clock);
        front = factory.location("Sala de venta");
        back = factory.location("Resguardo");
        supplier = factory.supplier("Comercial Ovalle");
        product = factory.product("ALM", "kg", "Frutos secos", "1001");
        hoy = clock.today();
    }
}
