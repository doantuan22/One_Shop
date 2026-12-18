package com.oneshop.config;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static com.oneshop.config.V3SchemaCompatibilityVerifier.*;

class V3SchemaCompatibilityVerifierTest {
    private List<KeyColumn> valid() {
        return List.of(new KeyColumn("UX_reviews_legacy_user_product","legacy_user_id","(case when (`order_item_id` is null) then `user_id` else NULL end)"),
                new KeyColumn("UX_reviews_legacy_user_product","legacy_product_id","(case when (`order_item_id` is null) then `product_id` else NULL end)"),
                new KeyColumn("UX_reviews_order_item","order_item_id",""));
    }
    @Test void acceptsCanonicalReviewKeys(){assertThatCode(()->requireCompatible(valid())).doesNotThrowAnyException();}
    @Test void refusesMissingMigration(){assertThatThrownBy(()->requireCompatible(List.of())).isInstanceOf(IllegalStateException.class);}
    @Test void refusesRetainedObsoleteGlobalKey(){
        var keys=new ArrayList<>(valid());
        keys.add(new KeyColumn("UQ_reviews_user_product","user_id",""));
        assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
    }
    @Test void refusesWrongGeneratedPredicateOrUnconditionalGlobalKey(){
        for (var key : List.of(new KeyColumn("UX_reviews_legacy_user_product","legacy_user_id",
                "(case when (`order_item_id` is not null) then `user_id` else NULL end)"),
                new KeyColumn("UX_reviews_legacy_user_product","user_id",""))) {
            var keys=new ArrayList<>(valid());
            keys.set(0,key);
            assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void refusesWrongOrderItemColumn(){
        var keys=new ArrayList<>(valid());
        keys.set(2,new KeyColumn("UX_reviews_order_item","user_id",""));
        assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
    }
}
