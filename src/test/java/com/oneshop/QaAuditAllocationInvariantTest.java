package com.oneshop;

import com.oneshop.service.allocation.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Deterministic generated cases enforce single-source invariant and permutation determinism. */
class QaAuditAllocationInvariantTest {
    @ParameterizedTest @ValueSource(longs={37,58,99})
    void generatedAllocationConservesStockAndDemand(long seed) {
        Random random=new Random(seed);
        for(int iteration=0;iteration<1000;iteration++) {
            List<AllocationDemand> demand=new ArrayList<>();List<StockOffer> offers=new ArrayList<>();
            int products=1+random.nextInt(5),stores=1+random.nextInt(5);
            for(long p=1;p<=products;p++)demand.add(new AllocationDemand(p,1+random.nextInt(8)));
            for(long s=1;s<=stores;s++)for(long p=1;p<=products;p++)
                offers.add(new StockOffer(s*100+p,s,p,random.nextInt(10)));
            AllocationResult result=AllocationEngine.allocate(demand,offers);
            boolean feasibleSingleSource=false;
            for(long s=1;s<=stores;s++) {
                long sid=s;
                if(demand.stream().allMatch(d->offers.stream()
                        .filter(o->o.storeId().equals(sid)&&o.productId().equals(d.productId()))
                        .mapToInt(StockOffer::available).sum()>=d.quantity())) {
                    feasibleSingleSource=true;break;
                }
            }
            assertThat(result.success()).as("seed %s case %s single-source feasibility",seed,iteration)
                    .isEqualTo(feasibleSingleSource);
            if(result.success()) {
                assertThat(result.singleStore()).isTrue();
                StoreAllocation store=result.stores().getFirst();
                Map<Long,Integer> allocated=new HashMap<>();Set<Long> seen=new HashSet<>();
                for(var line:store.lines()) {
                    StockOffer offer=offers.stream().filter(o->o.storeProductId().equals(line.storeProductId())).findFirst().orElseThrow();
                    assertThat(seen.add(line.storeProductId())).isTrue();
                    assertThat(store.storeId()).isEqualTo(offer.storeId());
                    assertThat(line.quantity()).isBetween(1,offer.available());
                    allocated.merge(line.productId(),line.quantity(),Integer::sum);
                }
                for(var d:demand)assertThat(allocated.get(d.productId())).isEqualTo(d.quantity());
                Collections.shuffle(demand,random);Collections.shuffle(offers,random);
                assertThat(AllocationEngine.allocate(demand,offers).signature()).as("permutation determinism")
                        .isEqualTo(result.signature());
            }
        }
    }
}
