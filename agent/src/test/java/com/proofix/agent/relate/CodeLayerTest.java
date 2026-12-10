package com.proofix.agent.relate;

import com.proofix.agent.setup.InitDetector;
import com.proofix.runner.graph.GraphModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeLayerTest {

    @TempDir
    Path tmp;

    @Test
    void everyEndpointItsHandlerAndTheCallsAreExported() throws Exception {
        GraphModel code = InitDetector.scanGraph(FixtureApp.create(tmp.resolve("app")));
        CypherScript s = new CypherScript();
        Map<String, String> ids = new HashMap<>();
        assertEquals(2, CodeLayer.add(code, s, ids));
        String text = s.text(List.of());

        assertTrue(text.contains("CREATE (:Endpoint {id: 'GET /orders/{id}', method: 'GET', path: '/orders/{id}'});"), text);
        assertTrue(text.contains("CREATE (:Endpoint {id: 'POST /orders', method: 'POST', path: '/orders'});"), text);
        assertTrue(text.contains("CREATE (:Method {id: 'com.acme.shop.OrderController.one(long)', class: 'com.acme.shop.OrderController', name: 'one'});"), text);
        assertTrue(text.contains("MATCH (a:Endpoint {id: 'GET /orders/{id}'}), (b:Method {id: 'com.acme.shop.OrderController.one(long)'}) CREATE (a)-[:HANDLED_BY]->(b);"), text);
        assertTrue(text.contains("(a:Method {id: 'com.acme.shop.OrderController.one(long)'}), (b:Method {id: 'com.acme.shop.OrderService.load(long)'}) CREATE (a)-[:CALLS]->(b);"), text);
        assertTrue(s.edges("CALLS") >= 3, "controller->service and service->both repositories");
        assertEquals(2, s.edges("HANDLED_BY"));

        assertFalse(text.contains("src/main"), "no file names");
        assertFalse(text.contains("sha"), "no hashes");
        assertFalse(text.contains("Datastore"), "only the L1 labels");
        assertEquals("com.acme.shop.OrderService.load(long)", ids.get("Method:com.acme.shop.OrderService.load(long)"));
    }

    @Test
    void anEmptyMapAddsNothing() throws Exception {
        CypherScript s = new CypherScript();
        assertEquals(0, CodeLayer.add(new GraphModel(List.of(), List.of(), 0, true, List.of()), s, new HashMap<>()));
        assertEquals(0, s.size());
    }
}
