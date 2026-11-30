package com.ufps.tramites.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import com.ufps.tramites.model.ProgramaAcademico;
import com.ufps.tramites.model.Solicitud;
import com.ufps.tramites.model.Usuario;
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
 * Hallazgo #1: la bandeja del Director (lista y detalle de Terminación de
 * Materias) mostraba «—» en «Valor» porque mapearConEstudiante no incluía
 * la clave costo. Verifica que las tres listas la traen con el valor real.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SolicitudServiceBandejaDirectorTest {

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
    @SuppressWarnings("unchecked")
    void bandejaDirector_incluyeCostoEnPendientesAprobadasYRechazadas() {
        ProgramaAcademico programa = new ProgramaAcademico();
        ReflectionTestUtils.setField(programa, "id", 1L);
        programa.setNombre("Maestría en Ingeniería");

        Usuario director = new Usuario();
        director.setCedula("DIR1");
        director.setProgramaAcademico(programa);

        Usuario estudiante = new Usuario();
        estudiante.setCedula("1111");
        estudiante.setNombreCompleto("Estudiante Prueba");
        estudiante.setProgramaAcademico(programa);

        when(usuarioRepository.findByProgramaAcademicoIdAndRol_Nombre(1L, "ESTUDIANTE"))
                .thenReturn(List.of(estudiante));
        when(solicitudRepository.findByCedulaInAndTipo(List.of("1111"), "TERMINACION_MATERIAS"))
                .thenReturn(List.of(
                        solicitud("EN_REVISION", 150000.0),
                        solicitud("APROBADA_DIRECTOR", 150000.0),
                        solicitud("RECHAZADA", 150000.0)));

        Map<String, Object> bandeja = solicitudService.obtenerBandejaDirector(director);

        for (String grupo : List.of("pendientes", "aprobadas", "rechazadas")) {
            List<Map<String, Object>> lista = (List<Map<String, Object>>) bandeja.get(grupo);
            assertThat(lista).as(grupo).hasSize(1);
            assertThat(lista.get(0)).as(grupo).containsEntry("costo", 150000.0);
        }
    }

    private static Solicitud solicitud(String estado, Double costo) {
        Solicitud s = new Solicitud();
        s.setCedula("1111");
        s.setTipo("TERMINACION_MATERIAS");
        s.setEstado(estado);
        s.setCosto(costo);
        s.setFechaSolicitud(LocalDate.of(2026, 11, 20));
        return s;
    }
}
