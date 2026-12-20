package com.photographer.focusstack.cr3.imageio;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class HttpRangeImageInputStreamTest {
    @Test void sparseReadsCacheRevisitsAndRejectInvalidResponses() throws Exception {
        byte[] source = new byte[150000];
        source[65536] = 45;
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
                int first = Integer.parseInt(range[0]);
                int last = Math.min(source.length - 1, Integer.parseInt(range[1]));
                exchange.getResponseHeaders().set("Content-Range", "bytes " + first + "-" + last + "/"
                        + (path.equals("/wrong") ? 100 : source.length));
                exchange.getResponseHeaders().set("ETag", path.equals("/change") && first > 0 ? "\"2\"" : "\"1\"");
                byte[] data = Arrays.copyOfRange(source, first, last + 1);
                exchange.sendResponseHeaders(path.equals("/full") ? 200 : 206, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            try (var in = new HttpRangeImageInputStream(uri, 131072)) {
                in.seek(65535);
                assertEquals(45, in.readUnsignedShort());
                in.seek(0);
                assertEquals(0, in.read());
                assertEquals(131072, in.bytesTransferred());
                in.seek(149999);
                assertThrows(IOException.class, in::read);
                in.seek(in.length());
                assertEquals(-1, in.read());
            }
            try (var in = new HttpRangeImageInputStream(uri.resolve("/change"), 200000)) {
                in.seek(65536);
                assertThrows(IOException.class, in::read);
            }
            for (String endpoint : new String[]{"/wrong", "/full"}) {
                assertThrows(IOException.class, () -> new HttpRangeImageInputStream(uri.resolve(endpoint), 200000));
            }
        } finally {
            server.stop(0);
        }
    }
}
