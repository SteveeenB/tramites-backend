package com.ufps.tramites.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.ufps.tramites.dto.AvanceAcademico;
import com.ufps.tramites.model.Admin;
import com.ufps.tramites.model.EstadoEstudiante;
import com.ufps.tramites.model.Estudiante;
import com.ufps.tramites.model.Solicitud;
import com.ufps.tramites.model.Usuario;
import com.ufps.tramites.repository.DocumentoSolicitudRepository;
import com.ufps.tramites.repository.EstadoEstudianteRepository;
import com.ufps.tramites.repository.EstudianteRepository;
import com.ufps.tramites.repository.SolicitudRepository;
import com.ufps.tramites.repository.TipoCertificadoRepository;
import com.ufps.tramites.repository.TipoSolicitudRepository;
import com.ufps.tramites.repository.UsuarioRepository;

// FIX TP-194 (Diego Bermúdez, 07/10/2026): se anota la clase con
// @Transactional porque la mayoría de operaciones de este service escriben
// en varias tablas (solicitud + estudiante + documento_solicitud +
// notificacion). Antes cualquier fallo intermedio dejaba estado
// inconsistente (I_integridad). Spring crea una transacción por método
// público; los que sólo leen quedan igualmente protegidos y hacen flush
// consistente.
@Service
@org.springframework.transaction.annotation.Transactional
public class SolicitudService {

    // Costo fijo del trámite de terminación de materias (COP) — valor de prueba
    private static final double COSTO_TERMINACION = 150_000.0;

    // Costo fijo de los derechos de grado (COP) — valor de prueba
    private static final double COSTO_GRADO = 250_000.0;

    private static final org.slf4j.Logger log
            = org.slf4j.LoggerFactory.getLogger(SolicitudService.class);

    @Autowired
    private SolicitudRepository solicitudRepository;

    @Autowired
    private UsuarioRepository usuarioRepository;

    @Autowired
    private com.ufps.tramites.repository.FechaGradoRepository fechaGradoRepository;

    @Autowired
    private EstudianteRepository estudianteRepository;

    @Autowired
    private EstadoEstudianteRepository estadoEstudianteRepository;

    @Autowired
    private NotificacionSseService notificacionSseService;

    @Autowired
    private NotificacionService notificacionService;

    @Autowired
    private ActaPdfGeneratorService actaPdfGeneratorService;

    @Autowired
    private DocumentoService documentoService;

    @Autowired
    private DocumentoSolicitudRepository documentoSolicitudRepository;

    // FIX TP-187 (Johan Bueno, 07/10/2026): dependencias para notificar al
    // Director tras el pago y a Posgrados tras la aprobación del Director.
    @Autowired
    private com.ufps.tramites.repository.AdminRepository adminRepository;

    // FIX TP-201 (Johan Bueno, 07/10/2026): persistir cada transición en
    // historial_estado_solicitud y cerrar la solicitud cuando entra en
    // estado final.
    @Autowired
    private com.ufps.tramites.repository.CambioEstadoSolicitudRepository cambioEstadoRepository;

    // FIX TP-201 (Johan Bueno, 07/10/2026): estados terminales que marcan
    // fechaCierre y aparecen en la lista de "cerradas" del historial.
    private static final java.util.Set<String> ESTADOS_FINALES = java.util.Set.of(
            "APROBADA", "APROBADA_POSGRADOS",
            "RECHAZADA", "RECHAZADA_POSGRADOS");

    // Tarjeta "En Proceso" de la bandeja de Posgrados y "solicitudesActivas" de
    // Reportes comparten esta definición para que siempre den el mismo número.
    public static final List<String> TIPOS_POSGRADOS = List.of("TERMINACION_MATERIAS", "GRADO");
    public static final java.util.Set<String> ESTADOS_ACTIVOS_POSGRADOS = java.util.Set.of("APROBADA_DIRECTOR");

    /** Centraliza la transición de estado: actualiza el campo, deja un
     *  rastro en historial_estado_solicitud y, si el nuevo estado es
     *  terminal, marca fechaCierre. No guarda la solicitud; el llamador
     *  conserva su save() habitual para no cambiar la secuencia de
     *  operaciones existente. */
    void cambiarEstado(com.ufps.tramites.model.Solicitud s, String nuevoEstado,
                       String actor, String actorTipo) {
        String anterior = s.getEstado();
        s.setEstado(nuevoEstado);
        if (ESTADOS_FINALES.contains(nuevoEstado) && s.getFechaCierre() == null) {
            s.setFechaCierre(LocalDateTime.now());
        }
        cambioEstadoRepository.save(new com.ufps.tramites.model.CambioEstadoSolicitud(
                s.getId(), anterior, nuevoEstado, LocalDateTime.now(), actor, actorTipo));
    }

    @Autowired
    @Lazy
    private PazYSalvoService pazYSalvoService;

    @Autowired
    CertificadoPdfService certificadoPdfService;

    @Autowired
    private TipoCertificadoRepository tipoCertificadoRepository;

    // FIX TP-190 (Johan Bueno, 07/10/2026): verificarCertificado debe
    // reconocer códigos UFPS-CERT-… que generan las constancias, no sólo
    // UFPS-TM-… del certificado de terminación.
    @Autowired
    private com.ufps.tramites.repository.SolicitudCertificadoRepository solicitudCertificadoRepository;

    @Autowired
    private TipoSolicitudRepository tipoSolicitudRepository;

    @Autowired
    private PlantillaCertificadoService plantillaCertificadoService;

    @Autowired
    private CorreoCertificadoService correoService;

    @Autowired
    private CorreoSolicitudService correoSolicitudService;

    @Autowired
    private AvanceAcademicoService avanceAcademicoService;

    private SincronizacionMatriculaService sincronizacionMatriculaService;

    @Autowired
    void setSincronizacionMatriculaService(SincronizacionMatriculaService sincronizacionMatriculaService) {
        this.sincronizacionMatriculaService = sincronizacionMatriculaService;
    }

    /**
     * Crea una solicitud de terminación de materias. Valida: período de
     * convocatoria, créditos aprobados y duplicados.
     */
    public Map<String, Object> crearSolicitudTerminacion(Usuario estudiante) {
        // 0. Validar contra Matrícula o su copia vigente (SC-03, N6). Va antes
        //    de los créditos porque puede actualizar los requeridos del programa.
        sincronizacionMatriculaService.verificarParaIniciarTramite(estudiante);

        // 1. Validar créditos (requisito reglamentario, RF16)
        Estudiante perfilEstudiante = estudianteRepository.findByUsuario(estudiante).orElse(null);
        AvanceAcademico avance = avanceAcademicoService.calcular(estudiante, perfilEstudiante);
        if (!avance.cumple()) {
            throw new IllegalStateException("No cumples los requisitos académicos. " + avance.mensaje());
        }

        LocalDate hoy = LocalDate.now();

        // 3. Verificar que no exista una solicitud activa del mismo tipo
        Optional<Solicitud> existente = solicitudRepository.findFirstByCedulaAndTipoOrderByIdDesc(
                estudiante.getCedula(), "TERMINACION_MATERIAS"
        );
        if (existente.isPresent() && !"RECHAZADA".equals(existente.get().getEstado())) {
            throw new IllegalStateException(
                    "Ya existe una solicitud de terminación de materias con estado: " + existente.get().getEstado()
            );
        }

        // 4. Crear y guardar la solicitud (doble-write: cedula + FK Estudiante)
        Solicitud solicitud = new Solicitud();
        solicitud.setCedula(estudiante.getCedula());
        solicitud.setEstudiante(perfilEstudiante);
        solicitud.setTipo("TERMINACION_MATERIAS");
        solicitud.setEstado("PENDIENTE_PAGO");
        solicitud.setFechaSolicitud(hoy);
        solicitud.setCosto(tipoSolicitudRepository.findByCodigo("TERMINACION_MATERIAS")
                .map(t -> t.getCosto()).orElse(COSTO_TERMINACION));
        solicitud.setObservaciones("Solicitud registrada por el sistema.");

        solicitudRepository.save(solicitud);
        solicitud.setRadicado(generarRadicado(solicitud));
        solicitudRepository.save(solicitud);

        // Notificar al director del programa
        if (estudiante.getProgramaAcademico() != null) {
            usuarioRepository
                .findByProgramaAcademicoIdAndRol_Nombre(estudiante.getProgramaAcademico().getId(), "DIRECTOR")
                .forEach(d -> correoSolicitudService.notificarDirectorNuevaSolicitud(solicitud, d.getCorreo()));
        }

        return construirRespuestaSolicitud(solicitud);
    }

    /**
     * Crea una solicitud de grado académico con su detalle y documentos
     * adjuntos. Requiere que la terminación de materias esté APROBADA y que no
     * exista solicitud de grado activa.
     */
    public Map<String, Object> crearSolicitudGrado(
            Usuario estudiante,
            String tituloProyecto,
            String resumen,
            String tipoProyecto,
            MultipartFile foto,
            MultipartFile actaSustentacion,
            MultipartFile certificadoIngles) throws IOException {

        // 1. Verificar que la terminación de materias esté aprobada (requisito previo)
        Optional<Solicitud> terminacion = solicitudRepository.findFirstByCedulaAndTipoOrderByIdDesc(
                estudiante.getCedula(), "TERMINACION_MATERIAS"
        );
        if (terminacion.isEmpty() || !"APROBADA".equals(terminacion.get().getEstado())) {
            throw new IllegalStateException(
                    "Debe tener la Terminación de Materias aprobada para solicitar el grado académico."
            );
        }

        // 2. Verificar que no exista ya una solicitud de grado activa
        Optional<Solicitud> existente = solicitudRepository.findFirstByCedulaAndTipoOrderByIdDesc(
                estudiante.getCedula(), "GRADO"
        );
        if (existente.isPresent() && !"RECHAZADA".equals(existente.get().getEstado())) {
            throw new IllegalStateException(
                    "Ya existe una solicitud de grado con estado: " + existente.get().getEstado()
            );
        }

        // Validar contra Matrícula o su copia vigente (SC-03, N6)
        sincronizacionMatriculaService.verificarParaIniciarTramite(estudiante);

        // 3. Crear y guardar la solicitud con los datos del proyecto
        //    (doble-write: cedula + FK Estudiante)
        Estudiante perfilEstudiante = estudianteRepository.findByUsuario(estudiante).orElse(null);
        Solicitud solicitud = new Solicitud();
        solicitud.setCedula(estudiante.getCedula());
        solicitud.setEstudiante(perfilEstudiante);
        solicitud.setTipo("GRADO");
        solicitud.setEstado("EN_REVISION");
        // FIX TP-161 (Diego Bermúdez, 07/10/2026): registrar fechaEnRevision
        // al crear la solicitud de grado para que AlertaDirectorService
        // pueda calcular el plazo de 48h del Director.
        solicitud.setFechaEnRevision(LocalDateTime.now());
        solicitud.setFechaSolicitud(LocalDate.now());
        solicitud.setCosto(tipoSolicitudRepository.findByCodigo("GRADO")
                .map(t -> t.getCosto()).orElse(COSTO_GRADO));
        solicitud.setObservaciones("Solicitud de grado registrada por el sistema.");
        solicitud.setTituloProyecto(tituloProyecto);
        solicitud.setResumenProyecto(resumen);
        solicitud.setTipoProyecto(tipoProyecto);
        solicitudRepository.save(solicitud);
        solicitud.setRadicado(generarRadicado(solicitud));
        solicitudRepository.save(solicitud);

        // 4. Subir documentos obligatorios
        documentoService.guardarDocumento(solicitud.getId(), foto, "FOTO_ESTUDIANTE");
        documentoService.guardarDocumento(solicitud.getId(), actaSustentacion, "ACTA_SUSTENTACION");

        // 5. Certificado de inglés es opcional
        if (certificadoIngles != null && !certificadoIngles.isEmpty()) {
            documentoService.guardarDocumento(solicitud.getId(), certificadoIngles, "CERTIFICADO_INGLES");
        }

        // Notificar al director del programa
        if (estudiante.getProgramaAcademico() != null) {
            usuarioRepository
                .findByProgramaAcademicoIdAndRol_Nombre(estudiante.getProgramaAcademico().getId(), "DIRECTOR")
                .forEach(d -> correoSolicitudService.notificarDirectorNuevaSolicitud(solicitud, d.getCorreo()));
        }

        return construirRespuestaSolicitud(solicitud);
    }

    /**
     * Retorna la bandeja del director agrupada por estado. Incluye todas las
     * solicitudes de TERMINACION_MATERIAS de los estudiantes del mismo programa
     * académico del director.
     */
    public Map<String, Object> obtenerBandejaDirector(Usuario director) {
        return obtenerBandejaDirector(director, null, null, null, null);
    }

    // FIX TP-201 (Johan Bueno, 07/10/2026): la bandeja del Director acepta
    // filtros opcionales (estado, desde, hasta, cedulaEstudiante). Si todos
    // vienen null, el comportamiento es el histórico (CP-048).
    public Map<String, Object> obtenerBandejaDirector(Usuario director,
                                                      String estadoFiltro,
                                                      LocalDate desde,
                                                      LocalDate hasta,
                                                      String cedulaEstudianteFiltro) {
        Long programaId = director.getProgramaAcademico() != null
                ? director.getProgramaAcademico().getId() : null;

        if (programaId == null) {
            return Map.of("pendientes", List.of(), "aprobadas", List.of(), "rechazadas", List.of());
        }

        List<Usuario> estudiantes = usuarioRepository.findByProgramaAcademicoIdAndRol_Nombre(programaId, "ESTUDIANTE");
        List<String> cedulas = estudiantes.stream().map(Usuario::getCedula).collect(Collectors.toList());
        Map<String, Usuario> porCedula = estudiantes.stream()
                .collect(Collectors.toMap(Usuario::getCedula, u -> u));

        List<Solicitud> todas = solicitudRepository.findByCedulaInAndTipo(cedulas, "TERMINACION_MATERIAS");

        if (estadoFiltro != null && !estadoFiltro.isBlank()) {
            String ef = estadoFiltro;
            todas = todas.stream().filter(s -> ef.equals(s.getEstado())).collect(Collectors.toList());
        }
        if (desde != null) {
            todas = todas.stream()
                    .filter(s -> s.getFechaSolicitud() != null && !s.getFechaSolicitud().isBefore(desde))
                    .collect(Collectors.toList());
        }
        if (hasta != null) {
            todas = todas.stream()
                    .filter(s -> s.getFechaSolicitud() != null && !s.getFechaSolicitud().isAfter(hasta))
                    .collect(Collectors.toList());
        }
        if (cedulaEstudianteFiltro != null && !cedulaEstudianteFiltro.isBlank()) {
            String cf = cedulaEstudianteFiltro.trim();
            todas = todas.stream()
                    .filter(s -> s.getCedula() != null && s.getCedula().contains(cf))
                    .collect(Collectors.toList());
        }

        // APROBADA_DIRECTOR (el director ya aprobó, falta Posgrados) y
        // RECHAZADA_POSGRADOS (Posgrados rechazó) no estaban en ningún grupo, así
        // que la solicitud desaparecía de las tres pestañas del director apenas
        // cambiaba de estado. Cada estado terminal o intermedio debe caer en una.
        List<Solicitud> pendientes = todas.stream()
                .filter(s -> "PENDIENTE_PAGO".equals(s.getEstado()) || "EN_REVISION".equals(s.getEstado()))
                .collect(Collectors.toList());
        List<Solicitud> aprobadas = todas.stream()
                .filter(s -> "APROBADA".equals(s.getEstado()) || "APROBADA_DIRECTOR".equals(s.getEstado()))
                .collect(Collectors.toList());
        List<Solicitud> rechazadas = todas.stream()
                .filter(s -> "RECHAZADA".equals(s.getEstado()) || "RECHAZADA_POSGRADOS".equals(s.getEstado()))
                .collect(Collectors.toList());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pendientes", mapearConEstudiante(pendientes, porCedula));
        response.put("aprobadas", mapearConEstudiante(aprobadas, porCedula));
        response.put("rechazadas", mapearConEstudiante(rechazadas, porCedula));
        return response;
    }

    // FIX TP-201 (Johan Bueno, 07/10/2026): historial cronológico de una
    // solicitud (estado anterior, nuevo, fecha, actor, actorTipo). Lo
    // consume GET /api/solicitudes/{id}/historial.
    public List<Map<String, Object>> obtenerHistorial(Long solicitudId) {
        return cambioEstadoRepository.findBySolicitudIdOrderByFechaAsc(solicitudId)
                .stream()
                .map(h -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("estadoAnterior", h.getEstadoAnterior());
                    m.put("estadoNuevo",    h.getEstadoNuevo());
                    m.put("fecha",          h.getFecha() != null ? h.getFecha().toString() : null);
                    m.put("actor",          h.getActor());
                    m.put("actorTipo",      h.getActorTipo());
                    return m;
                })
                .collect(Collectors.toList());
    }

    /**
     * Retorna la bandeja del director agrupada por estado, solo solicitudes de
     * GRADO de los estudiantes del mismo programa académico del director.
     */
    public Map<String, Object> obtenerBandejaGrado(Usuario director) {
        Long programaId = director.getProgramaAcademico() != null
                ? director.getProgramaAcademico().getId() : null;

        if (programaId == null) {
            return Map.of("pendientes", List.of(), "aprobadas", List.of(), "rechazadas", List.of());
        }

        List<Usuario> estudiantes = usuarioRepository.findByProgramaAcademicoIdAndRol_Nombre(programaId, "ESTUDIANTE");
        List<String> cedulas = estudiantes.stream().map(Usuario::getCedula).collect(Collectors.toList());
        Map<String, Usuario> porCedula = estudiantes.stream()
                .collect(Collectors.toMap(Usuario::getCedula, u -> u));

        List<Solicitud> todas = solicitudRepository.findByCedulaInAndTipo(cedulas, "GRADO");

        List<Solicitud> pendientes = todas.stream()
                .filter(s -> "EN_REVISION".equals(s.getEstado()) || "PENDIENTE_PAGO".equals(s.getEstado()))
                .collect(Collectors.toList());
        List<Solicitud> aprobadas = todas.stream()
                .filter(s -> "APROBADA".equals(s.getEstado()))
                .collect(Collectors.toList());
        List<Solicitud> rechazadas = todas.stream()
                .filter(s -> "RECHAZADA".equals(s.getEstado()))
                .collect(Collectors.toList());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pendientes", mapearGradoConEstudiante(pendientes, porCedula));
        response.put("aprobadas", mapearGradoConEstudiante(aprobadas, porCedula));
        response.put("rechazadas", mapearGradoConEstudiante(rechazadas, porCedula));
        return response;
    }

    private List<Map<String, Object>> mapearGradoConEstudiante(
            List<Solicitud> solicitudes, Map<String, Usuario> porCedula) {
        return solicitudes.stream().map(s -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", s.getId());
            map.put("radicado", s.getRadicado());
            map.put("tipo", s.getTipo());
            map.put("estado", s.getEstado());
            map.put("fechaSolicitud", s.getFechaSolicitud() != null ? s.getFechaSolicitud().toString() : null);
            map.put("observacionesDirector", s.getObservacionesDirector());
            map.put("tituloProyecto", s.getTituloProyecto());
            map.put("tipoProyecto", s.getTipoProyecto());
            map.put("resumenProyecto", s.getResumenProyecto());
            map.put("documentosCargados", documentoSolicitudRepository.countBySolicitudId(s.getId()));
            map.put("documentosRequeridos", 2);

            Usuario est = porCedula.get(s.getCedula());
            if (est != null) {
                AvanceAcademico avance = avanceAcademicoService.calcular(est);
                Map<String, Object> estMap = new LinkedHashMap<>();
                estMap.put("cedula", est.getCedula());
                estMap.put("nombre", est.getNombre());
                estMap.put("programa", est.getProgramaAcademico() != null
                        ? est.getProgramaAcademico().getNombre() : null);
                estMap.put("creditosAprobados", avance.aprobados());
                estMap.put("creditosRequeridos", avance.requeridos());
                map.put("estudiante", estMap);
            }
            return map;
        }).collect(Collectors.toList());
    }

    private List<Map<String, Object>> mapearConEstudiante(List<Solicitud> solicitudes,
            Map<String, Usuario> porCedula) {
        return solicitudes.stream().map(s -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", s.getId());
            map.put("radicado", s.getRadicado());
            map.put("tipo", s.getTipo());
            map.put("estado", s.getEstado());
            map.put("fechaSolicitud", s.getFechaSolicitud() != null ? s.getFechaSolicitud().toString() : null);
            map.put("costo", s.getCosto());
            map.put("observaciones", s.getObservaciones());

            Usuario est = porCedula.get(s.getCedula());
            if (est != null) {
                Map<String, Object> estMap = new LinkedHashMap<>();
                estMap.put("cedula", est.getCedula());
                estMap.put("nombre", est.getNombre());
                estMap.put("programa", est.getProgramaAcademico() != null
                        ? est.getProgramaAcademico().getNombre() : null);
                map.put("estudiante", estMap);
            }
            return map;
        }).collect(Collectors.toList());
    }

    /**
     * Aprueba una solicitud de terminación de materias pendiente.
     */
    public Map<String, Object> aprobarSolicitud(Long id) {
        return aprobarSolicitudConDirector(id, null);
    }

    public Map<String, Object> aprobarSolicitudConDirector(Long id, String cedulaDirector) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        // FIX TP-188 (Diego Bermúdez, 07/10/2026): el Director sólo puede
        // aprobar desde EN_REVISION. Antes aceptaba también PENDIENTE_PAGO,
        // dejando saltar el pago del estudiante (CP-010 / hallazgo
        // de flujo).
        if (!"EN_REVISION".equals(s.getEstado())) {
            throw new IllegalStateException(
                "Solo se pueden aprobar solicitudes en estado EN_REVISION. "
                + "Estado actual: " + s.getEstado());
        }
        String estadoAnterior = s.getEstado();
        String nuevoEstado = "TERMINACION_MATERIAS".equals(s.getTipo())
                ? "APROBADA_DIRECTOR"
                : "APROBADA";
        // FIX TP-201 (Johan Bueno, 07/10/2026): registrar la transición
        // en historial_estado_solicitud y marcar fechaCierre si es final.
        cambiarEstado(s, nuevoEstado, cedulaDirector, "USUARIO");
        s.setObservaciones("Aprobada por el director de programa.");
        // FIX TP-161 (Diego Bermúdez, 07/10/2026): trazabilidad de la
        // decisión del Director (campos ya existentes en el modelo que
        // antes quedaban en null).
        s.setDecision("APROBADA");
        s.setFechaDecision(LocalDateTime.now());
        if (cedulaDirector != null) {
            s.setCedulaDirector(cedulaDirector);
        }

        solicitudRepository.save(s);

        notificarEstudiante(s, estadoAnterior);
        // FIX TP-187 (Johan Bueno, 07/10/2026): tras la aprobación del
        // Director (TERMINACION_MATERIAS → APROBADA_DIRECTOR; GRADO →
        // APROBADA), Posgrados debe enterarse para atender el trámite.
        notificarPosgrados(s, estadoAnterior);
        usuarioRepository.findByCedula(s.getCedula())
                .ifPresent(est -> correoSolicitudService.notificarEstudianteAprobacion(s, est));

        // Si es solicitud de GRADO: marcar estado del estudiante e iniciar paz y salvo
        if ("GRADO".equals(s.getTipo())) {
            // Marcar al estudiante con pago de grado pendiente (vía catálogo)
            EstadoEstudiante pagoPendiente = resolverEstadoEstudiante("PAGO_GRADO_PENDIENTE");
            usuarioRepository.findByCedula(s.getCedula()).ifPresent(est ->
                estudianteRepository.findByUsuario(est).ifPresent(perfil -> {
                    perfil.setEstadoEstudiante(pagoPendiente);
                    estudianteRepository.save(perfil);
                })
            );
            // Iniciar proceso de paz y salvo
            if (cedulaDirector != null) {
                usuarioRepository.findByCedula(cedulaDirector).ifPresent(director
                        -> pazYSalvoService.iniciarProcesoPazYSalvo(s, director)
                );
            }
        }

        return construirRespuestaSolicitud(s);
    }

    /**
     * Rechaza una solicitud de terminación de materias pendiente.
     */
    public Map<String, Object> rechazarSolicitud(Long id, String motivo) {
        return rechazarSolicitud(id, motivo, null);
    }

    public Map<String, Object> rechazarSolicitud(Long id, String motivo, String cedulaDirector) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"PENDIENTE_PAGO".equals(s.getEstado()) && !"EN_REVISION".equals(s.getEstado())
                && !"APROBADA_DIRECTOR".equals(s.getEstado())) {
            throw new IllegalStateException("Solo se pueden rechazar solicitudes en estado pendiente");
        }
        if (motivo == null || motivo.isBlank()) {
            throw new IllegalStateException("Se requiere motivo de rechazo");
        }
        String estadoAnterior = s.getEstado();
        // FIX TP-201 (Johan Bueno, 07/10/2026): registra la transición y
        // marca fechaCierre (RECHAZADA es estado terminal).
        cambiarEstado(s, "RECHAZADA", cedulaDirector, "USUARIO");
        s.setObservaciones(motivo);
        // FIX TP-161 (Diego Bermúdez, 07/10/2026): trazabilidad del rechazo
        // (decision, fechaDecision, cedulaDirector, observacionesDirector)
        // antes quedaba en null, por lo que no había constancia del quien y
        // el cuándo.
        s.setDecision("RECHAZADA");
        s.setFechaDecision(LocalDateTime.now());
        s.setObservacionesDirector(motivo);
        if (cedulaDirector != null) {
            s.setCedulaDirector(cedulaDirector);
        }
        solicitudRepository.save(s);

        notificarEstudiante(s, estadoAnterior);
        usuarioRepository.findByCedula(s.getCedula())
                .ifPresent(est -> correoSolicitudService.notificarEstudianteRechazo(s, est));
        return construirRespuestaSolicitud(s);
    }

    private void notificarEstudiante(Solicitud s, String estadoAnterior) {
        notificacionSseService.notificarCambioEstado(s, estadoAnterior);
        usuarioRepository.findByCedula(s.getCedula())
                .ifPresent(est -> notificacionService.notificarEstudianteCambioEstado(s, est));
    }

    /**
     * Resuelve un {@link EstadoEstudiante} del catálogo `estados_estudiantes`
     * por nombre. Si no existe, lanza IllegalStateException — el seed inicial
     * del catálogo es responsabilidad de la migración SQL del Bloque 5e.
     */
    private EstadoEstudiante resolverEstadoEstudiante(String nombre) {
        return estadoEstudianteRepository.findByNombre(nombre)
                .orElseThrow(() -> new IllegalStateException(
                        "Estado de estudiante no encontrado en catálogo: " + nombre
                        + ". ¿Se ejecutó migracion_bloque5e_estados_estudiantes.sql?"));
    }

    /**
     * Retorna todas las solicitudes de un estudiante.
     */
    public List<Map<String, Object>> obtenerSolicitudesPorCedula(String cedula) {
        List<Solicitud> solicitudes = solicitudRepository.findByCedula(cedula);
        List<Map<String, Object>> resultado = new ArrayList<>();
        for (Solicitud s : solicitudes) {
            resultado.add(construirRespuestaSolicitud(s));
        }
        return resultado;
    }

    public Solicitud obtenerSolicitudPorId(Long id) {
        return solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
    }

    private String generarRadicado(Solicitud s) {
        int anio = s.getFechaSolicitud() != null ? s.getFechaSolicitud().getYear() : LocalDate.now().getYear();
        String tipo = "GRADO".equals(s.getTipo()) ? "GR" : "TM";
        return String.format("UFPS-%d-%s-%05d", anio, tipo, s.getId());
    }

    private Map<String, Object> construirRespuestaSolicitud(Solicitud s) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", s.getId());
        map.put("radicado", s.getRadicado());
        map.put("tipo", s.getTipo());
        map.put("estado", s.getEstado());
        map.put("fechaSolicitud", s.getFechaSolicitud() != null ? s.getFechaSolicitud().toString() : null);
        map.put("costo", s.getCosto());
        map.put("observaciones", s.getObservaciones());
        map.put("fechaDecision", s.getFechaDecision() != null ? s.getFechaDecision().toString() : null);
        map.put("observacionesDirector", s.getObservacionesDirector());
        map.put("liquidacion", construirLiquidacion(s));
        map.put("certificadoDisponible",
                "APROBADA".equals(s.getEstado()) && "TERMINACION_MATERIAS".equals(s.getTipo()));
        map.put("actaGenerada", s.isActaGenerada());

        if ("GRADO".equals(s.getTipo())) {
            map.put("tituloProyecto", s.getTituloProyecto());
            map.put("resumenProyecto", s.getResumenProyecto());
            map.put("tipoProyecto", s.getTipoProyecto());
            // Campos de progreso del proceso de grado
            map.put("estadoPagoGrado", s.getEstadoPagoGrado());
            map.put("fechaGrado", s.getFechaGrado() != null ? s.getFechaGrado().toString() : null);
            map.put("modalidadGrado", s.getModalidadGrado());
            map.put("pagoModalidadRealizado", s.getPagoModalidadRealizado() != null && s.getPagoModalidadRealizado());
        }

        return map;
    }

    private Map<String, Object> construirLiquidacion(Solicitud s) {
        Map<String, Object> liq = new LinkedHashMap<>();
        boolean esGrado = "GRADO".equals(s.getTipo());
        liq.put("concepto", esGrado ? "Derechos de Grado" : "Trámite de Terminación de Materias");
        liq.put("valor", s.getCosto());
        // FIX TP-193 (Johan Bueno, 07/10/2026): liquidación vence a los
        // 5 días hábiles (L-V, sin calendario de festivos documentado). Si
        // la fecha ya pasó, se regenera a partir de hoy para que el
        // estudiante pueda reintentar sin pedirle al soporte una nueva.
        java.time.LocalDate base = s.getFechaSolicitud();
        java.time.LocalDate limite = base != null
                ? com.ufps.tramites.util.FechaUtil.sumarDiasHabiles(base, 5)
                : null;
        if (com.ufps.tramites.util.FechaUtil.estaVencida(limite)) {
            limite = com.ufps.tramites.util.FechaUtil.sumarDiasHabiles(java.time.LocalDate.now(), 5);
            liq.put("regenerada", true);
        }
        liq.put("fechaLimite", limite != null ? limite.toString() : null);
        liq.put("instrucciones", "Realiza el pago en la ventanilla de Tesorería o por PSE antes de la fecha límite.");
        return liq;
    }

    /**
     * Registra el pago de derechos de grado (demo). Marca el campo
     * pagoGradoRealizado = true en la solicitud.
     */
    public Map<String, Object> registrarPagoGrado(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA".equals(s.getEstado()) || !"GRADO".equals(s.getTipo())) {
            throw new IllegalStateException("La solicitud no es una solicitud de grado aprobada");
        }
        // TP-188 exigía aquí todos los paz y salvos aprobados, pero el flujo del
        // estudiante es Paso 1 Pago → Paso 2 Paz y salvos → Paso 3 Fecha (los paz
        // y salvos solo se muestran cuando el pago ya está confirmado) y se
        // inician al aprobar el director, es decir, siempre están pendientes
        // cuando se paga. La regla hacía fallar el webhook de Wompi y el pago
        // quedaba en "en proceso" para siempre. La exigencia de paz y salvos se
        // mantiene donde es el último filtro: generarActa(). Si el equipo
        // prefiere exigirlos antes de pagar, hay que reordenar el flujo y
        // validarlo al crear el pago (POST /api/pagos/crear), no aquí.
        s.setEstadoPagoGrado("APROBADO");
        solicitudRepository.save(s);
        return construirRespuestaSolicitud(s);
    }

    public Map<String, Object> registrarPagoTerminacion(Long id) {
    Solicitud s = solicitudRepository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
    if (!"PENDIENTE_PAGO".equals(s.getEstado()) || !"TERMINACION_MATERIAS".equals(s.getTipo())) {
        throw new IllegalStateException("La solicitud no está pendiente de pago");
    }
    // FIX TP-201 (Johan Bueno, 07/10/2026): historial de la transición
    // PENDIENTE_PAGO → EN_REVISION. El actor es "SISTEMA" porque la gatilla
    // el webhook de Wompi, no una persona.
    cambiarEstado(s, "EN_REVISION", "SISTEMA_WOMPI", "SISTEMA");
    // FIX TP-161 (Diego Bermúdez, 07/10/2026): registrar fechaEnRevision
    // al confirmar el pago para que el plazo de 48h del Director arranque
    // cuando la solicitud realmente queda sobre su escritorio.
    s.setFechaEnRevision(LocalDateTime.now());
    solicitudRepository.save(s);
    notificarEstudiante(s, "PENDIENTE_PAGO");
    // FIX TP-187 (Johan Bueno, 07/10/2026): el Director del programa del
    // estudiante debe recibir la notificación de que llegó una solicitud
    // a su bandeja tras el pago.
    notificarDirectorDelPrograma(s, "PENDIENTE_PAGO");
    return construirRespuestaSolicitud(s);
}

    // FIX TP-187 (Johan Bueno, 07/10/2026): resuelve el director del
    // programa del estudiante dueño de la solicitud y le empuja el cambio
    // de estado por SSE + notificación persistida.
    private void notificarDirectorDelPrograma(Solicitud s, String estadoAnterior) {
        usuarioRepository.findByCedula(s.getCedula()).ifPresent(est -> {
            if (est.getProgramaAcademico() == null) return;
            Long programaId = est.getProgramaAcademico().getId();
            usuarioRepository.findByProgramaAcademicoIdAndRol_Nombre(programaId, "DIRECTOR")
                    .forEach(director -> {
                        notificacionSseService.notificarCambioEstadoA(director.getCedula(), s, estadoAnterior);
                        notificacionService.notificarEstudianteCambioEstado(s, director);
                    });
        });
    }

    // FIX TP-187 (Johan Bueno, 07/10/2026): broadcast a los admins
    // POSGRADOS cuando el Director aprueba, para que la solicitud aparezca
    // en su bandeja de inmediato.
    private void notificarPosgrados(Solicitud s, String estadoAnterior) {
        for (Admin a : adminRepository.findByTipo("POSGRADOS")) {
            notificacionSseService.notificarCambioEstadoA(a.getCodigo(), s, estadoAnterior);
        }
    }

    /**
     * Registra la fecha de graduación elegida por el estudiante. Requiere que
     * el pago ya esté registrado.
     */
    public Map<String, Object> registrarFechaGrado(Long id, LocalDate fechaGrado) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA".equals(s.getEstado()) || !"GRADO".equals(s.getTipo())) {
            throw new IllegalStateException("La solicitud no es una solicitud de grado aprobada");
        }
        if (!"APROBADO".equals(s.getEstadoPagoGrado())) {
            throw new IllegalStateException("El pago de grado no ha sido registrado");
        }
        // La fecha debe ser una de las que Posgrados publicó (activas y no
        // vencidas); si el estudiante ya eligió modalidad, debe coincidir con
        // la de la fecha para que no pueda saltarse el costo de la ceremonia.
        java.util.List<com.ufps.tramites.model.FechaGrado> publicadas = fechaGradoRepository
                .findByActivaTrueAndFechaGreaterThanEqualAndFecha(LocalDate.now(), fechaGrado);
        if (s.getModalidadGrado() != null) {
            publicadas = publicadas.stream()
                    .filter(f -> f.getModalidad().equals(s.getModalidadGrado()))
                    .collect(Collectors.toList());
        }
        if (publicadas.isEmpty()) {
            throw new IllegalStateException(
                "La fecha elegida no está disponible. Elige una de las fechas publicadas por la oficina de Posgrados.");
        }
        s.setFechaGrado(fechaGrado);
        solicitudRepository.save(s);
        return construirRespuestaSolicitud(s);
    }

    public Map<String, Object> registrarModalidadGrado(Long id, String modalidad) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADO".equals(s.getEstadoPagoGrado())) {
            throw new IllegalStateException("El pago de grado no ha sido completado");
        }
        if (!"CEREMONIA".equals(modalidad) && !"SECRETARIA".equals(modalidad)) {
            throw new IllegalArgumentException("Modalidad inválida. Use CEREMONIA o SECRETARIA");
        }
        s.setModalidadGrado(modalidad);
        if ("SECRETARIA".equals(modalidad)) {
            s.setPagoModalidadRealizado(true);
        }
        solicitudRepository.save(s);
        return construirRespuestaSolicitud(s);
    }

    public Map<String, Object> registrarPagoModalidad(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"CEREMONIA".equals(s.getModalidadGrado())) {
            throw new IllegalStateException("Solo aplica para modalidad CEREMONIA");
        }
        s.setPagoModalidadRealizado(true);
        solicitudRepository.save(s);
        return construirRespuestaSolicitud(s);
    }

    public Map<String, Object> verificarCertificado(String codigo) {
        // FIX TP-190 (Johan Bueno, 07/10/2026): se acepta tanto UFPS-TM-{id}-
        // {last4} del certificado de terminación como UFPS-CERT-{id}-{last4}
        // de las constancias (matrícula, buena conducta, registro calificado).
        // Antes el método solo entendía UFPS-TM-… y las constancias quedaban
        // "valido": false pese a estar correctamente emitidas (CP-039).
        if (codigo == null) return respuestaInvalida("Código de verificación inválido.");

        try {
            String[] partes = codigo.split("-");
            if (partes.length < 4 || !"UFPS".equals(partes[0])) {
                return respuestaInvalida("Código de verificación inválido.");
            }
            String tipo = partes[1];
            Long id = Long.parseLong(partes[2]);
            String last4 = partes[3];

            return switch (tipo) {
                case "TM"   -> verificarTerminacion(codigo, id, last4);
                case "CERT" -> verificarConstancia(codigo, id, last4);
                default      -> respuestaInvalida("Código de verificación inválido.");
            };
        } catch (Exception e) {
            return respuestaInvalida("Código de verificación inválido.");
        }
    }

    private Map<String, Object> verificarTerminacion(String codigo, Long solicitudId, String last4) {
        Solicitud s = solicitudRepository.findById(solicitudId).orElse(null);
        if (s == null || !"APROBADA".equals(s.getEstado()) || !"TERMINACION_MATERIAS".equals(s.getTipo())) {
            return respuestaInvalida("Certificado no encontrado o no válido.");
        }
        String cedulaReal = s.getCedula();
        if (cedulaReal == null || !cedulaReal.endsWith(last4)) {
            return respuestaInvalida("El código de verificación no coincide.");
        }
        Usuario est = usuarioRepository.findByCedula(cedulaReal).orElse(null);
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("valido", true);
        r.put("codigo", codigo);
        r.put("tipo", "Certificado de Terminación de Materias");
        r.put("nombre", est != null ? est.getNombre() : "—");
        r.put("cedula", cedulaReal);
        r.put("programa", est != null && est.getProgramaAcademico() != null ? est.getProgramaAcademico().getNombre() : "—");
        r.put("fechaAprobacion", s.getFechaSolicitud() != null ? s.getFechaSolicitud().toString() : "—");
        // Hallazgo #24: fecha legible para la verificación pública. "fechaAprobacion"
        // se conserva por compatibilidad; el frontend lee "fechaExpedicion".
        LocalDate fechaExp = s.getFechaDecision() != null
                ? s.getFechaDecision().toLocalDate() : s.getFechaSolicitud();
        r.put("fechaExpedicion", formatearFechaVerificacion(fechaExp));
        r.put("mensaje", "Certificado válido y auténtico.");
        return r;
    }

    private Map<String, Object> verificarConstancia(String codigo, Long certificadoId, String last4) {
        com.ufps.tramites.model.SolicitudCertificado c =
                solicitudCertificadoRepository.findById(certificadoId).orElse(null);
        if (c == null || c.getEstado() == null
                || !java.util.Set.of("GENERADO", "LISTO_RETIRO", "ENTREGADO").contains(c.getEstado())) {
            return respuestaInvalida("Certificado no encontrado o no válido.");
        }
        String cedulaReal = c.getCedula();
        if (cedulaReal == null || !cedulaReal.endsWith(last4)) {
            return respuestaInvalida("El código de verificación no coincide.");
        }
        Usuario est = usuarioRepository.findByCedula(cedulaReal).orElse(null);
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("valido", true);
        r.put("codigo", codigo);
        r.put("tipo", "Constancia académica");
        r.put("nombre", est != null ? est.getNombre() : "—");
        r.put("cedula", cedulaReal);
        r.put("programa", est != null && est.getProgramaAcademico() != null ? est.getProgramaAcademico().getNombre() : "—");
        r.put("fechaExpedicion", formatearFechaVerificacion(
                c.getFechaGeneracion() != null ? c.getFechaGeneracion().toLocalDate() : null));
        r.put("mensaje", "Constancia válida y auténtica.");
        return r;
    }

    private static final DateTimeFormatter FMT_FECHA_VERIFICACION =
            DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", new Locale("es", "CO"));

    /** «29 de noviembre de 2026»; "—" si no hay fecha (mismo vacío que el resto de la respuesta). */
    private static String formatearFechaVerificacion(LocalDate fecha) {
        return fecha != null ? fecha.format(FMT_FECHA_VERIFICACION) : "—";
    }

    private Map<String, Object> respuestaInvalida(String mensaje) {
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("valido", false);
        r.put("mensaje", mensaje);
        return r;
    }

    /**
     * Genera (o reutiliza) el acta de grado en PDF. En la primera llamada: 1.
     * Genera el PDF con datos institucionales y fecha de grado elegida. 2.
     * Marca al estudiante como GRADUADO en la base de datos. 3. Vincula el PDF
     * al expediente digital (DocumentoSolicitud tipo ACTA). En llamadas
     * posteriores devuelve el PDF ya guardado en disco.
     */
    public byte[] generarActa(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA".equals(s.getEstado())) {
            throw new IllegalStateException("El acta solo está disponible para solicitudes aprobadas");
        }
        if (!"GRADO".equals(s.getTipo())) {
            throw new IllegalStateException("Este endpoint es solo para solicitudes de tipo GRADO");
        }
        // FIX TP-188 (Diego Bermúdez, 07/10/2026): el acta exige todos los
        // paz y salvos aprobados; antes se podía generar con alguno
        // rechazado o pendiente (CP-023 / CP-027).
        if (!pazYSalvoService.todosAprobados(id)) {
            throw new IllegalStateException(
                "No se puede generar el acta: "
                + "aún hay paz y salvos pendientes o rechazados.");
        }

        // Si el acta ya fue generada, devolver la versión guardada en disco
        Optional<byte[]> actaExistente = documentoService.obtenerActa(id);
        if (actaExistente.isPresent() && actaExistente.get() != null) {
            // Actas generadas antes del fix quedaron con actaGenerada=false.
            if (!s.isActaGenerada()) {
                s.setActaGenerada(true);
                solicitudRepository.save(s);
            }
            return actaExistente.get();
        }

        // Primera generación: construir PDF
        Usuario est = usuarioRepository.findByCedula(s.getCedula()).orElse(null);
        String nombre = est != null ? est.getNombre() : "Estudiante";
        String cedula = s.getCedula();
        String codigo = est != null ? est.getCodigo() : "-";
        String programa = est != null && est.getProgramaAcademico() != null
                ? est.getProgramaAcademico().getNombre() : "-";

        Locale es = new Locale("es", "CO");
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd 'de' MMMM 'de' yyyy", es);
        String fechaAprobacion = s.getFechaDecision() != null
                ? s.getFechaDecision().toLocalDate().format(fmt)
                : (s.getFechaSolicitud() != null ? s.getFechaSolicitud().format(fmt)
                : LocalDate.now().format(fmt));

        String fechaExpedicion = LocalDate.now().format(fmt);

        // Fecha de grado elegida por el estudiante (o fecha de expedición como fallback)
        String fechaGradoStr = s.getFechaGrado() != null
                ? s.getFechaGrado().format(fmt)
                : fechaExpedicion;

        try {
            byte[] pdfBytes = actaPdfGeneratorService.generar(
                    nombre, cedula, codigo, programa,
                    fechaAprobacion, fechaExpedicion, fechaGradoStr, s.getRadicado());

            // Actualizar estado del estudiante a GRADUADO (vía catálogo)
            if (est != null) {
                EstadoEstudiante graduado = resolverEstadoEstudiante("GRADUADO");
                estudianteRepository.findByUsuario(est).ifPresent(perfil -> {
                    boolean yaGraduado = perfil.getEstadoEstudiante() != null
                            && "GRADUADO".equals(perfil.getEstadoEstudiante().getNombre());
                    if (!yaGraduado) {
                        perfil.setEstadoEstudiante(graduado);
                        estudianteRepository.save(perfil);
                    }
                });
            }

            // Vincular PDF al expediente digital
            documentoService.guardarActaComoDocumento(id, pdfBytes);
            s.setActaGenerada(true);
            solicitudRepository.save(s);

            return pdfBytes;
        } catch (IOException e) {
            throw new RuntimeException("Error al generar el PDF del acta de grado", e);
        }
    }

    /**
     * Retorna bandeja unificada para el rol POSGRADOS.
     */
    // FIX TP-188 (Diego Bermúdez, 07/10/2026): la bandeja de Posgrados sólo
    // debe mostrar solicitudes que ya pasaron por el Director: aprobadas por
    // Director/Posgrados, finalizadas o rechazadas. Antes incluía
    // PENDIENTE_PAGO y EN_REVISION, que son de la bandeja del Director
    // (CP-030).
    private static final java.util.Set<String> ESTADOS_BANDEJA_POSGRADOS = java.util.Set.of(
            "APROBADA_DIRECTOR",
            "APROBADA",
            "APROBADA_POSGRADOS",
            "RECHAZADA",
            "RECHAZADA_POSGRADOS");

    public Map<String, Object> getBandejaPosgrados() {
        List<Solicitud> terminacion = solicitudRepository.findByTipo("TERMINACION_MATERIAS").stream()
                .filter(s -> ESTADOS_BANDEJA_POSGRADOS.contains(s.getEstado()))
                .collect(Collectors.toList());
        List<Solicitud> grado = solicitudRepository.findByTipo("GRADO").stream()
                .filter(s -> ESTADOS_BANDEJA_POSGRADOS.contains(s.getEstado()))
                .collect(Collectors.toList());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("enProceso", solicitudRepository.countByTipoInAndEstadoIn(TIPOS_POSGRADOS, ESTADOS_ACTIVOS_POSGRADOS));
        resp.put("terminacion", terminacion.stream().map(s -> enriquecerConEstudiante(s)).collect(Collectors.toList()));
        resp.put("grado", grado.stream().map(s -> enriquecerConEstudiante(s)).collect(Collectors.toList()));
        return resp;
    }

    private Map<String, Object> enriquecerConEstudiante(Solicitud s) {
        Map<String, Object> m = construirRespuestaSolicitud(s);
        usuarioRepository.findByCedula(s.getCedula()).ifPresent(est -> {
            m.put("nombreEstudiante", est.getNombre());
            m.put("cedulaEstudiante", est.getCedula());
            m.put("codigoEstudiante", est.getCodigo());
            m.put("programa", est.getProgramaAcademico() != null ? est.getProgramaAcademico().getNombre() : null);
        });
        return m;
    }

    public boolean perteneceAEstudiante(Long solicitudId, String cedula) {
        return solicitudRepository.findById(solicitudId)
                .map(s -> cedula.equals(s.getCedula()))
                .orElse(false);
    }

    /**
     * TP-156: el estudiante descarga su acta de grado solo cuando la Oficina
     * de Posgrados ya la generó con {@link #generarActa(Long)}. Este método
     * no genera el PDF ni cambia el estado del estudiante: la formalización
     * del grado sigue siendo de Posgrados.
     */
    public byte[] obtenerActaParaEstudiante(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"GRADO".equals(s.getTipo()) || !"APROBADA".equals(s.getEstado())) {
            throw new IllegalStateException("El acta de grado solo existe para solicitudes de grado aprobadas");
        }
        return documentoService.obtenerActa(id)
                .filter(bytes -> bytes != null && bytes.length > 0)
                .orElseThrow(() -> new IllegalStateException(
                        "Tu acta de grado aún no ha sido generada por la Oficina de Posgrados"));
    }

    /**
     * Genera el certificado de terminación en PDF con QR de verificación.
     */
    public byte[] generarCertificadoPdf(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA".equals(s.getEstado())) {
            throw new IllegalStateException("El certificado solo está disponible para solicitudes aprobadas");
        }
        if (!"TERMINACION_MATERIAS".equals(s.getTipo())) {
            throw new IllegalStateException("Este tipo de solicitud no genera certificado");
        }
        Usuario est = usuarioRepository.findByCedula(s.getCedula()).orElse(null);
        String nombre = est != null ? est.getNombre() : "Estudiante";
        String codigo = est != null ? est.getCodigo() : "-";
        String programa = est != null && est.getProgramaAcademico() != null ? est.getProgramaAcademico().getNombre() : "-";
        Locale es = new Locale("es", "CO");
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd 'de' MMMM 'de' yyyy", es);
        String fechaAprobacion = s.getFechaSolicitud() != null ? s.getFechaSolicitud().format(fmt) : LocalDate.now().format(fmt);
        String fechaExpedicion = LocalDate.now().format(fmt);
        try {
            byte[] pdf = generarPdfTerminacion(nombre, s.getCedula(), codigo, programa,
                    fechaAprobacion, fechaExpedicion, id);
            s.setActaGenerada(true);
            solicitudRepository.save(s);
            return pdf;
        } catch (IOException e) {
            throw new RuntimeException("Error generando el PDF del certificado", e);
        }
    }

    private byte[] generarPdfTerminacion(String nombre, String cedula, String codigo,
                                         String programa, String fechaAprobacion,
                                         String fechaExpedicion, Long solicitudId) throws IOException {
        com.ufps.tramites.model.TipoCertificado tipo =
                tipoCertificadoRepository.findByCodigo("TERMINACION_MATERIAS").orElse(null);
        if (tipo != null && tipo.getPlantillaHtml() != null && !tipo.getPlantillaHtml().isBlank()) {
            String codigoVerif = "UFPS-TM-" + solicitudId + "-" + cedula.substring(Math.max(0, cedula.length() - 4));
            java.util.Map<String, String> vars = new java.util.LinkedHashMap<>();
            vars.put("nombre_completo", nombre);
            vars.put("cedula", cedula);
            vars.put("codigo_estudiantil", codigo);
            vars.put("programa", programa);
            vars.put("tipo_certificado", "Certificado de Terminación de Materias");
            vars.put("fecha_expedicion", fechaExpedicion);
            vars.put("fecha_aprobacion", fechaAprobacion);
            vars.put("numero_solicitud", String.valueOf(solicitudId));
            vars.put("codigo_verificacion", codigoVerif);
            vars.put("dependencia", "Sección de Posgrados");
            String htmlProcesado = plantillaCertificadoService.aplicarVariables(tipo.getPlantillaHtml(), vars);
            return plantillaCertificadoService.renderizarPdf(htmlProcesado);
        }
        return certificadoPdfService.generar(nombre, cedula, codigo, programa, fechaAprobacion, fechaExpedicion, solicitudId);
    }

    public byte[] aprobarPosgrados(Long id, Admin posgradosAdmin) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA_DIRECTOR".equals(s.getEstado())) {
            throw new IllegalStateException(
                    "La solicitud debe estar en estado 'Aprobada por director' para que posgrados pueda aprobarla. "
                    + "Estado actual: " + s.getEstado());
        }
        if (!"TERMINACION_MATERIAS".equals(s.getTipo())) {
            throw new IllegalStateException("Este endpoint solo aplica para solicitudes de terminación de materias.");
        }
        // La aprobación de Posgrados también deja rastro en historial_estado_solicitud
        // (antes cambiaba el estado directo y la transición no quedaba registrada).
        cambiarEstado(s, "APROBADA", posgradosAdmin != null ? posgradosAdmin.getCodigo() : null,
                posgradosAdmin != null ? "ADMIN" : "SISTEMA");
        if (posgradosAdmin != null) s.setPosgradosAdmin(posgradosAdmin);
        solicitudRepository.save(s);
        notificarEstudiante(s, "APROBADA_DIRECTOR");
        byte[] pdfBytes = generarCertificadoPdf(id); // sets actaGenerada=true
        try {
            usuarioRepository.findByCedula(s.getCedula()).ifPresent(est -> {
                if (est.getCorreo() != null && !est.getCorreo().isBlank()) {
                    correoService.enviarCertificadoPorCorreo(est, pdfBytes, id);
                }
            });
        } catch (Exception e) {
            log.warn("[POSGRADOS] No se pudo enviar el certificado por correo: {}", e.getMessage());
        }
        return pdfBytes;
    }

    /**
     * Genera el contenido de texto del certificado de terminación de materias.
     * Valida que la solicitud exista, sea de tipo TERMINACION_MATERIAS y esté
     * APROBADA.
     */
    public byte[] generarCertificado(Long id) {
        Solicitud s = solicitudRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada"));
        if (!"APROBADA".equals(s.getEstado())) {
            throw new IllegalStateException("El certificado solo está disponible para solicitudes aprobadas");
        }
        if (!"TERMINACION_MATERIAS".equals(s.getTipo())) {
            throw new IllegalStateException("Este tipo de solicitud no genera certificado");
        }

        Usuario est = usuarioRepository.findByCedula(s.getCedula()).orElse(null);
        String nombre = est != null ? est.getNombre() : "Estudiante";
        String cedula = s.getCedula();
        String codigo = est != null ? est.getCodigo() : "-";
        String programa = est != null && est.getProgramaAcademico() != null
                ? est.getProgramaAcademico().getNombre() : "-";
        String fecha = s.getFechaSolicitud() != null
                ? s.getFechaSolicitud().format(DateTimeFormatter.ofPattern("dd 'de' MMMM 'de' yyyy",
                        new java.util.Locale("es", "CO")))
                : LocalDate.now().toString();

        String contenido
                = "================================================================\n"
                + "       UNIVERSIDAD FRANCISCO DE PAULA SANTANDER\n"
                + "         SISTEMA DE TRAMITES DE POSGRADO\n"
                + "================================================================\n\n"
                + "         CERTIFICADO DE TERMINACION DE MATERIAS\n\n"
                + "Se certifica que el/la estudiante:\n\n"
                + "  Nombre:             " + nombre + "\n"
                + "  Cedula:             " + cedula + "\n"
                + "  Codigo estudiantil: " + codigo + "\n"
                + "  Programa:           " + programa + "\n\n"
                + "Ha cumplido satisfactoriamente con los requisitos academicos\n"
                + "establecidos para la Terminacion de Materias, segun resolucion\n"
                + "aprobada el " + fecha + ".\n\n"
                + "Expedido el: " + LocalDate.now().format(
                        DateTimeFormatter.ofPattern("dd 'de' MMMM 'de' yyyy",
                                new java.util.Locale("es", "CO"))) + "\n\n"
                + "================================================================\n"
                + "  UNIVERSIDAD FRANCISCO DE PAULA SANTANDER\n"
                + "  San Jose de Cucuta, Colombia\n"
                + "  Este documento es valido ante la oficina de\n"
                + "  Registro y Control Academico.\n"
                + "================================================================\n";

        return contenido.getBytes(StandardCharsets.UTF_8);
    }
}
