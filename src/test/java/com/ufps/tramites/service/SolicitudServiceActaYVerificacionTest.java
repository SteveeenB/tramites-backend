package com.ufps.tramites.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.ufps.tramites.model.Solicitud;
import com.ufps.tramites.model.SolicitudCertificado;
import com.ufps.tramites.repository.DocumentoSolicitudRepository;
import com.ufps.tramites.repository.EstadoEstudianteRepository;
import com.ufps.tramites.repository.EstudianteRepository;
import com.ufps.tramites.repository.SolicitudCertificadoRepository;
import com.ufps.tramites.repository.SolicitudRepository;
import com.ufps.tramites.repository.TipoCertificadoRepository;
import com.ufps.tramites.repository.TipoSolicitudRepository;
import com.ufps.tramites.repository.UsuarioRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * - generarActa marca actaGenerada=true (antes nunca se marcaba), también para
 *   actas ya guardadas antes del fix.
 * - Hallazgo #24: la verificación pública devuelve "fechaExpedicion" legible.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SolicitudServiceActaYVerificacionTest {

    @Mock private SolicitudRepository solicitudRepository;
    @Mock private SolicitudCertificadoRepository solicitudCertificadoRepository;
    @Mock private UsuarioRepository usuarioRepository;
    @Mock private EstudianteRepository estudianteRepository;
    @Mock private EstadoEstudianteRepository estadoEstudianteRepository;
    @Mock private NotificacionSseService notificacionSseService;
    @Mock private NotificacionService notificacionService;
    @Mock private ActaPdfGeneratorService actaPdfGeneratorService;
    @Mock private DocumentoService documentoService;
    @Mock private DocumentoSolicitudRepository documentoSolicitudRepository;
    @Mock private PazYSalvoService pazYSalvoService;
    @Mock private CertificadoPdfService certificadoPdfService;
    @Mock private TipoCertificadoRepository tipoCertificadoRepository;
    @Mock private TipoSolicitudRepository tipoSolicitudRepository;
    @Mock private PlantillaCertificadoService plantillaCertificadoService;
    @Mock private CorreoCertificadoService correoService;
    @Mock private CorreoSolicitudService correoSolicitudService;
    @Mock private SincronizacionMatriculaService sincronizacionMatriculaService;
    @Mock private com.ufps.tramites.repository.AdminRepository adminRepository;
    @Mock private com.ufps.tramites.repository.CambioEstadoSolicitudRepository cambioEstadoRepository;

    @InjectMocks
    private SolicitudService solicitudService;

    // ── generarActa ──────────────────────────────────────────────────────────

    private Solicitud gradoAprobada(boolean actaGenerada) {
        Solicitud s = new Solicitud();
        s.setCedula("1111");
        s.setTipo("GRADO");
        s.setEstado("APROBADA");
        s.setFechaSolicitud(LocalDate.of(2026, 11, 1));
        s.setActaGenerada(actaGenerada);
        when(solicitudRepository.findById(7L)).thenReturn(Optional.of(s));
        when(pazYSalvoService.todosAprobados(7L)).thenReturn(true);
        when(usuarioRepository.findByCedula("1111")).thenReturn(Optional.empty());
        return s;
    }

    @Test
    void generarActa_primeraGeneracion_marcaActaGeneradaYGuarda() throws Exception {
        Solicitud s = gradoAprobada(false);
        byte[] pdf = {1, 2, 3};
        when(documentoService.obtenerActa(7L)).thenReturn(Optional.empty());
        when(actaPdfGeneratorService.generar(anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), any())).thenReturn(pdf);

        byte[] r = solicitudService.generarActa(7L);

        assertThat(r).isEqualTo(pdf);
        assertThat(s.isActaGenerada()).isTrue();
        verify(documentoService).guardarActaComoDocumento(7L, pdf);
        verify(solicitudRepository).save(s);
    }

    @Test
    void generarActa_actaExistenteSinMarcar_laMarcaYGuarda() {
        Solicitud s = gradoAprobada(false);
        byte[] pdf = {9};
        when(documentoService.obtenerActa(7L)).thenReturn(Optional.of(pdf));

        byte[] r = solicitudService.generarActa(7L);

        assertThat(r).isEqualTo(pdf);
        assertThat(s.isActaGenerada()).isTrue();
        verify(solicitudRepository).save(s);
    }

    @Test
    void generarActa_actaExistenteYaMarcada_noVuelveAGuardar() {
        gradoAprobada(true);
        when(documentoService.obtenerActa(7L)).thenReturn(Optional.of(new byte[] {9}));

        solicitudService.generarActa(7L);

        verify(solicitudRepository, never()).save(any());
    }

    // ── Verificación pública (hallazgo #24) ─────────────────────────────────

    @Test
    void verificarConstancia_devuelveFechaExpedicionFormateada() {
        SolicitudCertificado c = new SolicitudCertificado();
        c.setId(5L);
        c.setEstado("GENERADO");
        c.setCedula("1098765432");
        c.setFechaGeneracion(LocalDateTime.of(2026, 11, 5, 15, 40));
        when(solicitudCertificadoRepository.findById(5L)).thenReturn(Optional.of(c));
        when(usuarioRepository.findByCedula("1098765432")).thenReturn(Optional.empty());

        Map<String, Object> r = solicitudService.verificarCertificado("UFPS-CERT-5-5432");

        assertThat(r).containsEntry("valido", true)
                .containsEntry("fechaExpedicion", "5 de noviembre de 2026");
    }

    @Test
    void verificarTerminacion_fechaExpedicionEsLaFechaDeDecision() {
        Solicitud s = new Solicitud();
        s.setTipo("TERMINACION_MATERIAS");
        s.setEstado("APROBADA");
        s.setCedula("1234567890");
        s.setFechaSolicitud(LocalDate.of(2026, 11, 2));
        s.setFechaDecision(LocalDateTime.of(2026, 11, 29, 10, 0));
        when(solicitudRepository.findById(10L)).thenReturn(Optional.of(s));
        when(usuarioRepository.findByCedula("1234567890")).thenReturn(Optional.empty());

        Map<String, Object> r = solicitudService.verificarCertificado("UFPS-TM-10-7890");

        assertThat(r).containsEntry("valido", true)
                .containsEntry("fechaExpedicion", "29 de noviembre de 2026")
                // se conserva el campo anterior por compatibilidad
                .containsEntry("fechaAprobacion", "2026-11-02");
    }

    @Test
    void verificarTerminacion_sinFechaDecision_usaFechaSolicitud() {
        Solicitud s = new Solicitud();
        s.setTipo("TERMINACION_MATERIAS");
        s.setEstado("APROBADA");
        s.setCedula("1234567890");
        s.setFechaSolicitud(LocalDate.of(2026, 11, 2));
        when(solicitudRepository.findById(10L)).thenReturn(Optional.of(s));
        when(usuarioRepository.findByCedula("1234567890")).thenReturn(Optional.empty());

        Map<String, Object> r = solicitudService.verificarCertificado("UFPS-TM-10-7890");

        assertThat(r).containsEntry("fechaExpedicion", "2 de noviembre de 2026");
    }
}
