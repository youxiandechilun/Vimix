package com.vimix.agent.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AgentHostRecoveryClientTest {
    @Test void queriesAndRedeliversOnlyTheNamedReceiptAndAcceptsDeliveredAcknowledgement() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var request=new AtomicReference<String>();var token=new AtomicReference<String>();
        server.createContext("/units/original/recovery",exchange->{
            request.set(exchange.getRequestMethod()+" "+exchange.getRequestURI().getPath());
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] body="{\"unitId\":\"original\",\"state\":\"DELIVERY_PENDING\",\"executionEnded\":true,\"billingConfirmed\":false}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/units/original/recover",exchange->{
            request.set(exchange.getRequestMethod()+" "+exchange.getRequestURI().getPath());
            byte[] body="{\"unitId\":\"original\",\"state\":\"DELIVERED\",\"executionEnded\":true,\"billingConfirmed\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        try {
            var properties=mock(VimixProperties.class);
            when(properties.agentHostUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
            when(properties.internalToken()).thenReturn("private-fixture-token");
            var client=new AgentHostClient(JsonMapper.builder().build(),properties);
            assertEquals("DELIVERY_PENDING",client.recovery("original",false).state());
            assertEquals("GET /units/original/recovery",request.get());
            assertEquals("private-fixture-token",token.get());
            assertTrue(client.recovery("original",true).billingConfirmed());
            assertEquals("POST /units/original/recover",request.get());
        } finally {server.stop(0);}
    }

    @Test void aDifferentUnitOrUnrecognizedStatusCannotBecomeRecoveryProof() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            byte[] body="{\"unitId\":\"other\",\"state\":\"DELIVERY_PENDING\",\"private\":\"secret\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        try {
            var properties=mock(VimixProperties.class);
            when(properties.agentHostUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
            when(properties.internalToken()).thenReturn("fixture");
            var client=new AgentHostClient(JsonMapper.builder().build(),properties);
            assertFalse(assertThrows(BusinessException.class,()->client.recovery("original",false)).getMessage().contains("secret"));
        } finally {server.stop(0);}
    }
}
