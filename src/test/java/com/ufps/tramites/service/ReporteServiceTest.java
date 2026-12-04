package com.ufps.tramites.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.TestPropertySource;

import com.ufps.tramites.model.Estudiante;
import com.ufps.tramites.model.Pago;
import com.ufps.tramites.model.ProgramaAcademico;
import com.ufps.tramites.model.Solicitud;
import com.ufps.tramites.model.SolicitudCertificado;
import com.ufps.tramites.model.TipoCertificado;
import com.ufps.tramites.model.Usuario;
import com.ufps.tramites.repository.PagoRepository;
import com.ufps.tramites.repository.SolicitudCertificadoRepository;
import com.ufps.tramites.repository.SolicitudRepository;

// Prueba ReporteService contra H2 real (mismas propiedades del perfil h2, fijadas
// con @TestPropertySource como en SolicitudRepositoryTest) para validar también
// las consultas JPQL de agregación.
@DataJpaTest
@AutoConfigureTestDatabase
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:reporte-service-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "spring.sql.init.mode=never"
})
class ReporteServiceTest {

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

    @Autowired private TestEntityManager em;
    @Autowired private SolicitudRepository solicitudRepository;
    @Autowired private PagoRepository pagoRepository;
    @Autowired private SolicitudCertificadoRepository certificadoRepository;

    private ReporteService service;

    @BeforeEach
    void setUp() {
        // "Hoy" = 15/11/2026 para que el rango por defecto sea determinista.
        Clock clock = Clock.fixed(LocalDateTime.of(2026, 11, 15, 10, 0).atZone(BOGOTA).toInstant(), BOGOTA);
        service = new ReporteService(solicitudRepository, pagoRepository, certificadoRepository, clock);
    }

    // ── Rango por defecto ────────────────────────────────────────────────────

    @Test
    void sinFechas_usaDelDiaUnoDelMesAHoy() {
        em.persist(solicitud("GRADO", "EN_REVISION", LocalDate.of(2026, 11, 1)));
        em.persist(solicitud("GRADO", "APROBADA", LocalDate.of(2026, 11, 15)));
        em.persist(solicitud("GRADO", "EN_REVISION", LocalDate.of(2026, 10, 31)));   // fuera
        em.persist(solicitud("GRADO", "EN_REVISION", LocalDate.of(2026, 11, 16)));   // fuera
        em.persist(solicitud("TERMINACION_MATERIAS", "PENDIENTE_PAGO", LocalDate.of(2026, 11, 5)));
        em.persist(solicitud("TERMINACION_MATERIAS", "RECHAZADA_POSGRADOS", LocalDate.of(2026, 11, 5)));
        // En Proceso de Posgrados = APROBADA_DIRECTOR en TERMINACION_MATERIAS o GRADO
        em.persist(solicitud("GRADO", "APROBADA_DIRECTOR", LocalDate.of(2026, 10, 2)));  // fuera del mes, sí activa
        em.persist(solicitud("TERMINACION_MATERIAS", "APROBADA_DIRECTOR", LocalDate.of(2026, 11, 9)));
        em.flush();

        Map<String, Object> r = service.generarResumen(null, null);

        assertThat(r.get("desde")).isEqualTo("2026-11-01");
        assertThat(r.get("hasta")).isEqualTo("2026-11-15");
        Map<String, Object> m = metricas(r);
        assertThat(m.get("solicitudesGrado")).isEqualTo(2L);
        // Activas = mismo conteo que "En Proceso" de la bandeja (APROBADA_DIRECTOR de
        // TERMINACION/GRADO), sin importar la fecha. EN_REVISION, PENDIENTE_PAGO y las
        // finales no cuentan.
        assertThat(m.get("solicitudesActivas")).isEqualTo(2L);
    }

    @Test
    void certificadosEmitidos_cuentaSoloLosGeneradosEnElRango() {
        em.persist(certificado("CONSTANCIA_MATRICULA", "GENERADO", 6500.0, null, LocalDateTime.of(2026, 11, 10, 9, 0)));
        em.persist(certificado("CONSTANCIA_MATRICULA", "GENERADO", 6500.0, null, LocalDateTime.of(2026, 11, 30, 23, 59)));
        em.persist(certificado("CONSTANCIA_MATRICULA", "GENERADO", 6500.0, null, LocalDateTime.of(2026, 12, 1, 0, 0))); // fuera
        em.flush();

        Map<String, Object> r = service.generarResumen(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertThat(metricas(r).get("certificadosEmitidos")).isEqualTo(2L);
    }

    // ── Ingresos ─────────────────────────────────────────────────────────────

    @Test
    void ingresos_agrupaPorTramiteSinContarDosVecesLosCertificados() {
        LocalDateTime enRango = LocalDateTime.of(2026, 11, 10, 12, 0);
        em.persist(pago("P1", "TERMINACION", 150_000_00L, "APROBADO", enRango));
        em.persist(pago("P2", "TERMINACION", 150_000_00L, "APROBADO", enRango.plusDays(1)));
        em.persist(pago("P3", "GRADO", 250_000_00L, "APROBADO", enRango));
        em.persist(pago("P4", "MODALIDAD_CEREMONIA", 40_000_00L, "RECHAZADO", enRango));        // no aprobado
        em.persist(pago("P5", "GRADO", 250_000_00L, "APROBADO", LocalDateTime.of(2026, 10, 1, 8, 0))); // fuera

        TipoCertificado tipo = new TipoCertificado();
        tipo.setCodigo("CONSTANCIA_MATRICULA");
        tipo.setLabel("CONSTANCIA MATRICULA ACADEMICA POSGRADO");
        em.persist(tipo);

        // Certificado pagado por Wompi: queda en tp_pagos (CERTIFICADO) Y en la solicitud.
        SolicitudCertificado viaWompi = em.persist(
                certificado("CONSTANCIA_MATRICULA", "GENERADO", 6500.0, enRango, enRango));
        em.persist(pago("P6", "CERTIFICADO", 6500_00L, "APROBADO", enRango, viaWompi.getId()));
        // Certificado con pago directo: solo queda en la solicitud.
        em.persist(certificado("CONSTANCIA_MATRICULA", "PAGADO", 6500.0, enRango, null));
        // Sin pagar: no suma.
        em.persist(certificado("CONSTANCIA_MATRICULA", "PENDIENTE_PAGO", 6500.0, null, null));
        em.flush();

        Map<String, Object> r = service.generarResumen(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        // 2×150.000 + 250.000 + 2×6.500 (el certificado Wompi se cuenta una sola vez)
        assertThat((BigDecimal) metricas(r).get("ingresos")).isEqualByComparingTo("563000");

        List<Map<String, Object>> filas = lista(r, "ingresosPorTramite");
        assertThat(filas).extracting(f -> f.get("tramite")).containsExactly(
                "Terminación de Materias",
                "Derechos de Grado",
                "Certificado: CONSTANCIA MATRICULA ACADEMICA POSGRADO");
        assertThat(filas).extracting(f -> f.get("cantidad")).containsExactly(2L, 1L, 2L);
        assertThat((BigDecimal) filas.get(0).get("total")).isEqualByComparingTo("300000");
        assertThat((BigDecimal) filas.get(1).get("total")).isEqualByComparingTo("250000");
        assertThat((BigDecimal) filas.get(2).get("total")).isEqualByComparingTo("13000");
    }

    @Test
    void ingresos_ubicaElPagoPorFechaCreacionAunqueElWebhookLoActualiceDespues() {
        // Creado en noviembre; un reenvío del webhook de Wompi lo actualizó en diciembre.
        Pago creadoEnNoviembre = pago("P7", "GRADO", 250_000_00L, "APROBADO", LocalDateTime.of(2026, 11, 28, 9, 0));
        creadoEnNoviembre.setFechaActualizacion(LocalDateTime.of(2026, 12, 2, 16, 0));
        em.persist(creadoEnNoviembre);
        // Creado en octubre pero actualizado en noviembre: no es de noviembre.
        Pago creadoEnOctubre = pago("P8", "TERMINACION", 150_000_00L, "APROBADO", LocalDateTime.of(2026, 10, 30, 9, 0));
        creadoEnOctubre.setFechaActualizacion(LocalDateTime.of(2026, 11, 3, 10, 0));
        em.persist(creadoEnOctubre);
        em.flush();

        Map<String, Object> r = service.generarResumen(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        assertThat((BigDecimal) metricas(r).get("ingresos")).isEqualByComparingTo("250000");
        assertThat(lista(r, "ingresosPorTramite")).extracting(f -> f.get("tramite"))
                .containsExactly("Derechos de Grado");
    }

    // ── Tiempos por director ────────────────────────────────────────────────

    @Test
    void tiemposDirector_promediaDiasConUnDecimalYOrdenaDescendente() {
        ProgramaAcademico maestria = new ProgramaAcademico();
        maestria.setNombre("Maestría en Ingeniería");
        em.persist(maestria);
        ProgramaAcademico especializacion = new ProgramaAcademico();
        especializacion.setNombre("Especialización en Gerencia");
        em.persist(especializacion);

        em.persist(usuario("D1", "Ana Directora", null));
        em.persist(usuario("D2", "Luis Director", null));
        // Estudiante sin FK en la solicitud: el programa sale del Usuario por cédula.
        em.persist(usuario("E2", "Estudiante Dos", especializacion));

        Estudiante e1 = new Estudiante();
        e1.setCedula("E1");
        e1.setPrograma(maestria);
        em.persist(e1);

        LocalDateTime base = LocalDateTime.of(2026, 11, 3, 8, 0);
        // D1: 2 días y 1 día → 1.5
        em.persist(decidida("E1", e1, "D1", base, base.plusDays(2), null));
        em.persist(decidida("E1", e1, "D1", base, base.plusDays(1), null));
        // D2: sin fechaEnRevision → usa fechaSolicitud (3/11 00:00) hasta 6/11 00:00 → 3.0
        em.persist(decidida("E2", null, "D2", null, LocalDateTime.of(2026, 11, 6, 0, 0), LocalDate.of(2026, 11, 3)));
        // Excluidas: sin director y decisión fuera del rango
        em.persist(decidida("E1", e1, null, base, base.plusDays(5), null));
        em.persist(decidida("E1", e1, "D1", base.minusMonths(2), base.minusMonths(1), null));
        em.flush();

        Map<String, Object> r = service.generarResumen(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        List<Map<String, Object>> tiempos = lista(r, "tiemposDirector");
        assertThat(tiempos).hasSize(2);
        assertThat(tiempos.get(0)).containsEntry("director", "Luis Director")
                .containsEntry("programa", "Especialización en Gerencia")
                .containsEntry("solicitudes", 1L)
                .containsEntry("promedioDias", 3.0);
        assertThat(tiempos.get(1)).containsEntry("director", "Ana Directora")
                .containsEntry("programa", "Maestría en Ingeniería")
                .containsEntry("solicitudes", 2L)
                .containsEntry("promedioDias", 1.5);
    }

    // ── Rango vacío y validación ────────────────────────────────────────────

    @Test
    void rangoSinDatos_devuelveCerosYListasVacias() {
        Map<String, Object> r = service.generarResumen(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 31));

        Map<String, Object> m = metricas(r);
        assertThat(m.get("solicitudesActivas")).isEqualTo(0L);
        assertThat(m.get("certificadosEmitidos")).isEqualTo(0L);
        assertThat(m.get("solicitudesGrado")).isEqualTo(0L);
        assertThat((BigDecimal) m.get("ingresos")).isEqualByComparingTo("0");
        assertThat(lista(r, "ingresosPorTramite")).isEmpty();
        assertThat(lista(r, "tiemposDirector")).isEmpty();
    }

    @Test
    void desdePosteriorAHasta_lanzaErrorEnEspanol() {
        assertThatThrownBy(() -> service.generarResumen(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("La fecha inicial no puede ser posterior a la final");
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private static Map<String, Object> metricas(Map<String, Object> r) {
        return (Map<String, Object>) r.get("metricas");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> lista(Map<String, Object> r, String clave) {
        return (List<Map<String, Object>>) r.get(clave);
    }

    private static Solicitud solicitud(String tipo, String estado, LocalDate fecha) {
        Solicitud s = new Solicitud();
        s.setCedula("111");
        s.setTipo(tipo);
        s.setEstado(estado);
        s.setFechaSolicitud(fecha);
        return s;
    }

    private static Solicitud decidida(String cedula, Estudiante est, String cedulaDirector,
                                      LocalDateTime enRevision, LocalDateTime decision, LocalDate fechaSolicitud) {
        Solicitud s = new Solicitud();
        s.setCedula(cedula);
        s.setEstudiante(est);
        s.setTipo("TERMINACION_MATERIAS");
        s.setEstado("APROBADA_DIRECTOR");
        s.setCedulaDirector(cedulaDirector);
        s.setFechaEnRevision(enRevision);
        s.setFechaDecision(decision);
        s.setFechaSolicitud(fechaSolicitud);
        return s;
    }

    private static Usuario usuario(String cedula, String nombre, ProgramaAcademico programa) {
        Usuario u = new Usuario();
        u.setCedula(cedula);
        u.setNombreCompleto(nombre);
        u.setProgramaAcademico(programa);
        return u;
    }

    private static Pago pago(String ref, String tipo, long centavos, String estado, LocalDateTime fecha) {
        return pago(ref, tipo, centavos, estado, fecha, 1L);
    }

    private static Pago pago(String ref, String tipo, long centavos, String estado,
                             LocalDateTime fecha, Long solicitudId) {
        Pago p = new Pago();
        p.setReferencia(ref);
        p.setSolicitudId(solicitudId);
        p.setTipoPago(tipo);
        p.setMontoCentavos(centavos);
        p.setEstado(estado);
        p.setFechaCreacion(fecha);
        p.setFechaActualizacion(fecha);
        return p;
    }

    private static SolicitudCertificado certificado(String tipo, String estado, Double costo,
                                                    LocalDateTime fechaPago, LocalDateTime fechaGeneracion) {
        SolicitudCertificado c = new SolicitudCertificado();
        c.setCedula("111");
        c.setTipoCertificado(tipo);
        c.setEstado(estado);
        c.setCosto(costo);
        c.setFechaSolicitud(LocalDate.of(2026, 11, 1));
        c.setFechaPago(fechaPago);
        c.setFechaGeneracion(fechaGeneracion);
        return c;
    }
}
