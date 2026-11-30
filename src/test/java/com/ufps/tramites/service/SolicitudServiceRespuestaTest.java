package com.ufps.tramites.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.ufps.tramites.model.Solicitud;
import com.ufps.tramites.repository.DocumentoSolicitudRepository;
import com.ufps.tramites.repository.EstadoEstudianteRepository;
import com.ufps.tramites.repository.EstudianteRepository;
import com.ufps.tramites.repository.SolicitudRepository;
import com.ufps.tramites.repository.TipoCertificadoRepository;
import com.ufps.tramites.repository.TipoSolicitudRepository;
import com.ufps.tramites.repository.UsuarioRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Hallazgo #13: la Etapa 1 del estudiante mostraba «Fecha de aprobación —» y
 * no las observaciones del Director porque construirRespuestaSolicitud no
 * incluía fechaDecision ni observacionesDirector. Se prueba a través de
 * obtenerSolicitudesPorCedula (GET /api/solicitudes), que usa ese método.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SolicitudServiceRespuestaTest {

    @Mock private SolicitudRepository solicitudRepository;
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

    @Test
    void solicitudDecidida_devuelveFechaDecisionIsoYObservacionesDirector() {
        Solicitud s = solicitud("APROBADA");
        s.setFechaDecision(LocalDateTime.of(2026, 11, 20, 14, 30, 15));
        s.setObservacionesDirector("Cumple todos los requisitos.");
        when(solicitudRepository.findByCedula("1111")).thenReturn(List.of(s));

        Map<String, Object> r = solicitudService.obtenerSolicitudesPorCedula("1111").get(0);

        assertThat(r).containsEntry("fechaDecision", "2026-11-20T14:30:15")
                .containsEntry("observacionesDirector", "Cumple todos los requisitos.");
    }

    @Test
    void solicitudSinDecision_devuelveAmbosCamposEnNull() {
        when(solicitudRepository.findByCedula("1111")).thenReturn(List.of(solicitud("EN_REVISION")));

        Map<String, Object> r = solicitudService.obtenerSolicitudesPorCedula("1111").get(0);

        assertThat(r).containsEntry("fechaDecision", null)
                .containsEntry("observacionesDirector", null);
    }

    private static Solicitud solicitud(String estado) {
        Solicitud s = new Solicitud();
        s.setCedula("1111");
        s.setTipo("TERMINACION_MATERIAS");
        s.setEstado(estado);
        s.setCosto(150000.0);
        s.setFechaSolicitud(LocalDate.of(2026, 11, 10));
        return s;
    }
}
