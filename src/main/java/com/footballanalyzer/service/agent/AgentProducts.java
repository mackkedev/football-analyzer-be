package com.footballanalyzer.service.agent;

import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The products the agent plays (stryktipset, europatipset), each with its own round provider. */
@Component
public class AgentProducts {

    private final Map<String, StryktipsetProvider> byKey = new LinkedHashMap<>();

    public AgentProducts(List<StryktipsetProvider> providers) {
        for (StryktipsetProvider p : providers) {
            if (byKey.put(p.key(), p) != null) {
                throw new IllegalStateException("Två agentkällor för produkten " + p.key() + ".");
            }
        }
    }

    /** stryktipset or europatipset; null or blank = stryktipset. Unknown products give a 400. */
    public StryktipsetProvider provider(String key) {
        String k = key == null || key.isBlank() ? TipsProduct.STRYKTIPSET : TipsProduct.base(key);
        StryktipsetProvider p = byKey.get(k);
        if (p == null) {
            throw new IllegalArgumentException("Agenten finns inte för produkten '" + key + "'. Finns: " + byKey.keySet());
        }
        return p;
    }

    /** The provider whose rounds the draw belongs to. */
    public StryktipsetProvider forDraw(StryktipsetDraw draw) {
        for (StryktipsetProvider p : byKey.values()) {
            if (p.product().equals(draw.getProduct())) return p;
        }
        throw new IllegalArgumentException("Omgång " + draw.getDrawNumber() + " (" + draw.getProduct()
                + ") hör inte till någon agent.");
    }

    public Set<String> keys() {
        return byKey.keySet();
    }
}
