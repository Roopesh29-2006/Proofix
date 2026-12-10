package com.proofix.agent.relate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A small Spring app on disk for the export tests: GET /orders/{id} and POST /orders handled by
 * OrderController, which calls OrderService, which calls OrderRepository (a JpaRepository of
 * PurchaseLine, table "purchase_lines") and LineNoteRepository (entity LineNote, no @Table).
 */
final class FixtureApp {
    private FixtureApp() {}

    static void write(Path root, String rel, String text) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    static Path create(Path root) throws IOException {
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion>
                <parent><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-parent</artifactId>
                <version>3.4.1</version><relativePath/></parent>
                <groupId>com.acme</groupId><artifactId>shop</artifactId><version>1</version>
                <dependencies>
                <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
                <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-jpa</artifactId></dependency>
                <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId></dependency>
                </dependencies>
                </project>
                """);
        String pkg = "src/main/java/com/acme/shop/";
        write(root, pkg + "ShopApplication.java", """
                package com.acme.shop;
                import org.springframework.boot.autoconfigure.SpringBootApplication;
                @SpringBootApplication
                public class ShopApplication { public static void main(String[] a) {} }
                """);
        write(root, pkg + "OrderController.java", """
                package com.acme.shop;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class OrderController {
                    private final OrderService service;
                    OrderController(OrderService service) { this.service = service; }
                    @GetMapping("/orders/{id}") public String one(@PathVariable long id) { return service.load(id); }
                    @PostMapping("/orders") public String add() { return service.load(0); }
                }
                """);
        write(root, pkg + "OrderService.java", """
                package com.acme.shop;
                import org.springframework.stereotype.Service;
                @Service
                public class OrderService {
                    private final OrderRepository orders;
                    private final LineNoteRepository notes;
                    OrderService(OrderRepository orders, LineNoteRepository notes) { this.orders = orders; this.notes = notes; }
                    public String load(long id) { orders.findById(id); notes.findById(id); return ""; }
                }
                """);
        write(root, pkg + "OrderRepository.java", """
                package com.acme.shop;
                import org.springframework.data.jpa.repository.JpaRepository;
                public interface OrderRepository extends JpaRepository<PurchaseLine, Long> {}
                """);
        write(root, pkg + "LineNoteRepository.java", """
                package com.acme.shop;
                import org.springframework.data.repository.CrudRepository;
                public interface LineNoteRepository extends CrudRepository<LineNote, Long> {}
                """);
        write(root, pkg + "PurchaseLine.java", """
                package com.acme.shop;
                import jakarta.persistence.*;
                @Entity
                @Table(name = "purchase_lines")
                public class PurchaseLine { @Id Long id; }
                """);
        write(root, pkg + "LineNote.java", """
                package com.acme.shop;
                import jakarta.persistence.*;
                @Entity
                public class LineNote { @Id Long id; }
                """);
        return root;
    }
}
