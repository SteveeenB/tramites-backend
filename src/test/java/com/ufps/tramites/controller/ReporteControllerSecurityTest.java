package com.ufps.tramites.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.ufps.tramites.model.Rol;
import com.ufps.tramites.model.Usuario;
import com.ufps.tramites.security.JwtService;

// Seguridad de GET /api/reportes/resumen con la cadena real de filtros (JWT +
// @PreAuthorize). Propiedades del perfil h2 fijadas igual que en TramitesApplicationTests.
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:reporte-security-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class ReporteControllerSecurityTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;

    private String tokenConRol(String rolNombre) {
        Rol rol = new Rol();
        rol.setNombre(rolNombre);
        Usuario u = new Usuario();
        u.setCedula("999" + rolNombre);
        u.setRol(rol);
        return "Bearer " + jwtService.generateToken(u);
    }

    @Test
    void estudiante_recibe403() throws Exception {
        mockMvc.perform(get("/api/reportes/resumen").header("Authorization", tokenConRol("ESTUDIANTE")))
                .andExpect(status().isForbidden());
    }

    @Test
    void sinToken_recibe401() throws Exception {
        mockMvc.perform(get("/api/reportes/resumen"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void posgrados_recibe200() throws Exception {
        mockMvc.perform(get("/api/reportes/resumen")
                        .param("desde", "2026-11-01").param("hasta", "2026-11-30")
                        .header("Authorization", tokenConRol("POSGRADOS")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.desde").value("2026-11-01"))
                .andExpect(jsonPath("$.metricas.ingresos").exists());
    }

    @Test
    void desdePosteriorAHasta_recibe400ConMensaje() throws Exception {
        mockMvc.perform(get("/api/reportes/resumen")
                        .param("desde", "2026-11-30").param("hasta", "2026-11-01")
                        .header("Authorization", tokenConRol("ADMIN")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("La fecha inicial no puede ser posterior a la final"));
    }

    @Test
    void fechaMalFormada_recibe400() throws Exception {
        mockMvc.perform(get("/api/reportes/resumen")
                        .param("desde", "2026-13-01")
                        .header("Authorization", tokenConRol("ADMIN")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }
}
