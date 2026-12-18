package com.oneshop;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import com.oneshop.config.V3SchemaCompatibilityVerifier;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Explicit read integrity and read-only startup verification on the isolated *_test database. */
class DatabaseV3RegressionIntegrationTest extends V3RegressionTestSupport {
    @Value("${spring.jpa.hibernate.ddl-auto}") String ddl;

    @Test void allTablesHaveEnforcedConstraintsAndHibernateOnlyValidates(){
        assertThat(ddl).isEqualTo("validate");
        assertThat(count("select count(*) from information_schema.tables where table_schema=database() and table_type='BASE TABLE'")).isEqualTo(37);
        assertThat(count("select @@foreign_key_checks")).isOne();
        for (String type : List.of("FOREIGN KEY", "CHECK")) {
            String constraints = " from information_schema.table_constraints where table_schema=database() and constraint_type=?";
            assertThat(count("select count(*)" + constraints, type)).isPositive();
            assertThat(count("select count(*)" + constraints + " and enforced='NO'", type)).isZero();
        }
    }

    @Test void noOrphansInvalidSourcesNegativeStockOrRepeatedRestoration(){
        for(String sql:List.of(
                "select count(*) from order_items i left join order_fulfillments f on f.fulfillment_id=i.fulfillment_id left join store_products sp on sp.store_product_id=i.store_product_id where f.fulfillment_id is null or sp.store_product_id is null or f.order_id<>i.order_id or f.store_id<>sp.store_id",
                "select count(*) from reviews r left join order_items i on i.order_item_id=r.order_item_id where r.order_item_id is not null and (i.order_item_id is null or i.order_id<>r.order_id)",
                "select count(*) from review_replies p left join reviews r on r.review_id=p.review_id where r.review_id is null",
                "select count(*) from payments p left join orders o on o.order_id=p.order_id where o.order_id is null",
                "select count(*) from inventory_movements m left join store_products p on p.store_product_id=m.store_product_id where p.store_product_id is null or m.quantity_after<>m.quantity_before+m.quantity_change",
                "select count(*) from store_products where quantity<0 or reserved_quantity<0 or reserved_quantity>quantity",
                "select count(*) from store_products s where reserved_quantity<>(select coalesce(sum(r.quantity),0) from stock_reservations r where r.store_product_id=s.store_product_id and r.status='ACTIVE')",
                "select count(*) from (select reference_order_id,store_product_id from inventory_movements where type='CANCEL_ORDER' group by reference_order_id,store_product_id having count(*)>1) d"))
            assertThat(count(sql)).as(sql).isZero();
    }

    @Test void schemaVerificationIsRepeatableAndPreservesEveryTable() {
        assertThat(jdbc.queryForObject("select database()", String.class)).endsWith("_test");
        var before = MySqlFixtures.checksums(jdbc);
        var verifier = new V3SchemaCompatibilityVerifier(jdbc);
        verifier.afterSingletonsInstantiated();
        verifier.afterSingletonsInstantiated();
        assertThat(MySqlFixtures.checksums(jdbc)).isEqualTo(before);
    }
}
