package com.ufps.tramites.config;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

// El preflight de un PATCH debe ser aceptado: sin "PATCH" en CorsConfig el
// navegador bloqueaba los cuatro endpoints @PatchMapping. Usa el mismo origen
// que la aplicación tiene configurado (cors.allowed-origin) y las propiedades
// del perfil h2 fijadas igual que en TramitesApplicationTests.
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:cors-preflight-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driverClassName=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "spring.sql.init.mode=never",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration",
        "demo.auth.enabled=true",
        "jwt.secret=test-only-not-for-production-min-32-characters-ok"
})
class CorsConfigPreflightTest {

    @Autowired private MockMvc mockMvc;

    @Value("${cors.allowed-origin}")
    private String origenPermitido;

    @Test
    void preflightPatch_aFechasGrado_permitePatch() throws Exception {
        mockMvc.perform(options("/api/fechas-grado/1")
                        .header("Origin", origenPermitido)
                        .header("Access-Control-Request-Method", "PATCH"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", origenPermitido))
                .andExpect(header().string("Access-Control-Allow-Methods", containsString("PATCH")));
    }
}
