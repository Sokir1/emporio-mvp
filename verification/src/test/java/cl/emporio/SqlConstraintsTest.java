package cl.emporio;

import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifica las migraciones reales V1 + V2 + V3 sobre una base H2 en modo
 * MariaDB: las restricciones CHECK rechazan datos fuera de dominio y los
 * índices compuestos existen en el orden de columnas esperado. V2 conserva
 * los índices originales y V3 agrega los CHECK y los índices nuevos. No usa
 * el esquema create-drop de Hibernate: ejecuta los mismos archivos que Flyway
 * en MariaDB.
 */
@DisplayName("Migración SQL: restricciones e índices")
class SqlConstraintsTest {

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void aplicarMigraciones() {
        String url = "jdbc:h2:mem:emporio_esquema;MODE=MariaDB;DB_CLOSE_DELAY=-1";
        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .load()
            .migrate();
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(url);
        dataSource.setUser("sa");
        dataSource.setPassword("");
        jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void limpiarDatos() {
        jdbc.update("delete from movements");
        jdbc.update("delete from sale_lines");
        jdbc.update("delete from sales");
        jdbc.update("delete from lots");
        jdbc.update("delete from products");
        jdbc.update("delete from locations");
        jdbc.update("delete from suppliers");
    }

    @Test
    @DisplayName("V1, V2 y V3 se aplican con Flyway y registran tres migraciones exitosas")
    void migracionesAplicadas() {
        assertThat(jdbc.queryForObject("""
            select count(*) from "flyway_schema_history" where "version" is not null
            """, Integer.class)).isEqualTo(3);
    }

    @Test
    @DisplayName("CHECK de V1 y V3 rechaza unidad, categoría, precio, cantidad, calidad, medio de pago y tipo inválidos")
    void restriccionesRechazanValoresInvalidos() {
        long producto = producto("SQL-OK", "kg", "1000");
        long ubicacion = ubicacion("Sala SQL");
        long lote = lote(producto, ubicacion, "APTO", "1");
        long venta = venta("EFECTIVO");

        assertThatThrownBy(() -> producto("SQL-UNIDAD", "litro", "1000"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> producto("SQL-PRECIO", "kg", "-1"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> {
            jdbc.update("""
                insert into products(sku, name, category, unit, minimum_stock, sale_price, active)
                values ('SQL-CATEGORIA', 'Producto inválido', 'Lácteos', 'kg', 0, 1000, true)
                """);
        }).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> lote(producto, ubicacion, "APTO", "-1"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> lote(producto, ubicacion, "DUDOSO", "1"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> venta("BITCOIN"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> movimiento(lote, "EXPLOSION"))
            .isInstanceOf(DataIntegrityViolationException.class);

        // Los valores de dominio válidos y los límites permitidos siguen entrando.
        long sinPrecio = producto("SQL-CERO", "unidad", "0");
        long loteCero = lote(sinPrecio, ubicacion, "APTO", "0");
        long ventaTransferencia = venta("TRANSFERENCIA");
        assertThatCode(() -> movimiento(loteCero, "VENTA")).doesNotThrowAnyException();
        assertThatCode(() -> movimiento(lote, "ANULACIÓN")).doesNotThrowAnyException();
        assertThat(venta).isPositive();
        assertThat(ventaTransferencia).isPositive();
    }

    @Test
    @DisplayName("El índice FEFO compuesto y los índices de historial existen con sus columnas")
    void indicesCompuestos() {
        assertThat(columnasIndice("LOTS", "ix_lot_fefo_completo"))
            .containsExactly("PRODUCT_ID", "LOCATION_ID", "QUALITY", "EXPIRES_ON", "RECEIVED_ON", "ID");
        assertThat(columnasIndice("LOTS", "ix_lot_quality_expiry"))
            .containsExactly("QUALITY", "EXPIRES_ON");
        assertThat(columnasIndice("MOVEMENTS", "ix_movement_created_desc"))
            .containsExactly("CREATED_AT");
        assertThat(columnasIndice("MOVEMENTS", "ix_movement_kind_created"))
            .containsExactly("KIND", "CREATED_AT");
        assertThat(columnasIndice("SALES", "ix_sale_created_desc"))
            .containsExactly("CREATED_AT");
        assertThat(columnasIndice("SALES", "ix_sale_payment_created"))
            .containsExactly("PAYMENT_METHOD", "CREATED_AT");
    }

    private static List<String> columnasIndice(String tabla, String indice) {
        List<Map<String, Object>> filas = jdbc.queryForList("""
            select column_name from information_schema.index_columns
            where table_name = ? and lower(index_name) = ?
            order by ordinal_position
            """, tabla, indice);
        return filas.stream().map(fila -> String.valueOf(fila.get("COLUMN_NAME"))).toList();
    }

    private static long producto(String sku, String unidad, String precio) {
        jdbc.update("""
            insert into products(sku, name, category, unit, minimum_stock, sale_price, active)
            values (?, ?, 'Frutos secos', ?, 0, ?, true)
            """, sku, "Producto " + sku, unidad, new BigDecimal(precio));
        return jdbc.queryForObject("select id from products where sku = ?", Long.class, sku);
    }

    private static long ubicacion(String nombre) {
        jdbc.update("insert into locations(name, description) values (?, 'Prueba SQL')", nombre);
        return jdbc.queryForObject("select id from locations where name = ?", Long.class, nombre);
    }

    private static long lote(long producto, long ubicacion, String calidad, String cantidad) {
        jdbc.update("""
            insert into lots(product_id, location_id, code, quantity, unit_cost, received_on, quality)
            values (?, ?, ?, ?, 500, current_date, ?)
            """, producto, ubicacion, "LOTE-" + System.nanoTime(), new BigDecimal(cantidad), calidad);
        return jdbc.queryForObject("select max(id) from lots", Long.class);
    }

    private static long venta(String medioPago) {
        jdbc.update("""
            insert into sales(created_at, actor, payment_method, total, cancelled)
            values (current_timestamp, 'pruebas-sql', ?, 1000, false)
            """, medioPago);
        return jdbc.queryForObject("select max(id) from sales", Long.class);
    }

    private static long movimiento(long lote, String tipo) {
        jdbc.update("""
            insert into movements(lot_id, created_at, kind, quantity, actor, reason)
            values (?, current_timestamp, ?, 1, 'pruebas-sql', 'Auditoría de prueba')
            """, lote, tipo);
        return jdbc.queryForObject("select max(id) from movements", Long.class);
    }
}
