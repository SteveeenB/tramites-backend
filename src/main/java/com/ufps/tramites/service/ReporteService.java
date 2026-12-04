package com.ufps.tramites.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ufps.tramites.repository.PagoRepository;
import com.ufps.tramites.repository.SolicitudCertificadoRepository;
import com.ufps.tramites.repository.SolicitudRepository;

/**
 * Reportes de gestión para la Unidad de Posgrados (GET /api/reportes/resumen).
 * Solo lectura; todas las cifras salen de consultas agregadas o filtradas por
 * rango, nunca de findAll().
 *
 * Fuentes:
 *  - solicitudesActivas: tp_solicitud de TIPOS_POSGRADOS en ESTADOS_ACTIVOS_POSGRADOS,
 *    la misma definición de la tarjeta "En Proceso" de la bandeja de Posgrados
 *    (es una foto actual, no depende del rango).
 *  - certificadosEmitidos: tp_solicitud_certificado con fechaGeneracion en el rango.
 *  - solicitudesGrado: tp_solicitud tipo GRADO con fechaSolicitud en el rango.
 *  - Ingresos de trámites (TERMINACION, GRADO, MODALIDAD_CEREMONIA): tp_pagos APROBADO,
 *    ubicados en el periodo por la fecha de creación del pago (fechaCreacion), que no
 *    cambia; fechaActualizacion se mueve con cada reenvío del webhook de Wompi.
 *  - Ingresos de certificados: tp_solicitud_certificado (costo, fechaPago, estados pagados).
 *    El pago vía Wompi también deja una fila CERTIFICADO en tp_pagos, pero el pago
 *    directo (CertificadoService.simularPago) no; por eso la fuente única de certificados
 *    es tp_solicitud_certificado y las filas CERTIFICADO de tp_pagos se excluyen.
 *  - tiemposDirector: tp_solicitud con fechaDecision en el rango y cedulaDirector no nulo.
 */
@Service
public class ReporteService {

    static final String ERROR_RANGO = "La fecha inicial no puede ser posterior a la final";

    /** Estados de tp_solicitud_certificado en los que el pago ya se recibió. */
    static final Set<String> ESTADOS_CERTIFICADO_PAGADO = Set.of(
            "PAGADO", "EN_GENERACION_PDF", "GENERADO", "GENERACION_FALLIDA",
            "LISTO_RETIRO", "ENTREGADO");

    private static final Map<String, String> NOMBRES_TIPO_PAGO = Map.of(
            "TERMINACION", "Terminación de Materias",
            "GRADO", "Derechos de Grado",
            "MODALIDAD_CEREMONIA", "Ceremonia de Grado");

    private final SolicitudRepository solicitudRepository;
    private final PagoRepository pagoRepository;
    private final SolicitudCertificadoRepository certificadoRepository;
    private final Clock clock;

    @Autowired
    public ReporteService(SolicitudRepository solicitudRepository,
                          PagoRepository pagoRepository,
                          SolicitudCertificadoRepository certificadoRepository) {
        this(solicitudRepository, pagoRepository, certificadoRepository, Clock.systemDefaultZone());
    }

    ReporteService(SolicitudRepository solicitudRepository,
                   PagoRepository pagoRepository,
                   SolicitudCertificadoRepository certificadoRepository,
                   Clock clock) {
        this.solicitudRepository = solicitudRepository;
        this.pagoRepository = pagoRepository;
        this.certificadoRepository = certificadoRepository;
        this.clock = clock;
    }

    /**
     * Arma el resumen para [desde, hasta] (ambos inclusive).
     * Sin fechas: del día 1 del mes actual a hoy. Si solo falta una, se completa
     * con el mismo criterio (hasta = hoy; desde = día 1 del mes de "hasta").
     *
     * @throws IllegalArgumentException si desde es posterior a hasta
     */
    @Transactional(readOnly = true)
    public Map<String, Object> generarResumen(LocalDate desde, LocalDate hasta) {
        LocalDate fin = hasta != null ? hasta : LocalDate.now(clock);
        LocalDate inicio = desde != null ? desde : fin.withDayOfMonth(1);
        if (inicio.isAfter(fin)) {
            throw new IllegalArgumentException(ERROR_RANGO);
        }

        // Rango semiabierto [inicio 00:00, fin+1 00:00) para columnas DATETIME.
        LocalDateTime desdeTs = inicio.atStartOfDay();
        LocalDateTime hastaExclusivo = fin.plusDays(1).atStartOfDay();

        List<Map<String, Object>> ingresosPorTramite = ingresosPorTramite(desdeTs, hastaExclusivo);
        BigDecimal totalIngresos = ingresosPorTramite.stream()
                .map(m -> (BigDecimal) m.get("total"))
                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);

        Map<String, Object> metricas = new LinkedHashMap<>();
        metricas.put("solicitudesActivas",
                solicitudRepository.countByTipoInAndEstadoIn(
                        SolicitudService.TIPOS_POSGRADOS, SolicitudService.ESTADOS_ACTIVOS_POSGRADOS));
        metricas.put("certificadosEmitidos",
                certificadoRepository.contarGenerados(desdeTs, hastaExclusivo));
        metricas.put("solicitudesGrado",
                solicitudRepository.countByTipoAndFechaSolicitudBetween("GRADO", inicio, fin));
        metricas.put("ingresos", totalIngresos);

        Map<String, Object> respuesta = new LinkedHashMap<>();
        respuesta.put("desde", inicio.toString());
        respuesta.put("hasta", fin.toString());
        respuesta.put("metricas", metricas);
        respuesta.put("ingresosPorTramite", ingresosPorTramite);
        respuesta.put("tiemposDirector", tiemposDirector(desdeTs, hastaExclusivo));
        return respuesta;
    }

    private List<Map<String, Object>> ingresosPorTramite(LocalDateTime desde, LocalDateTime hastaExclusivo) {
        List<Map<String, Object>> filas = new ArrayList<>();

        for (Object[] r : pagoRepository.sumarAprobadosPorTipo(desde, hastaExclusivo)) {
            String tipo = (String) r[0];
            long centavos = ((Number) r[2]).longValue();
            filas.add(filaIngreso(NOMBRES_TIPO_PAGO.getOrDefault(tipo, tipo != null ? tipo : "Otro"),
                    ((Number) r[1]).longValue(), BigDecimal.valueOf(centavos, 2)));
        }

        for (Object[] r : certificadoRepository.sumarPagadosPorTipo(
                ESTADOS_CERTIFICADO_PAGADO, desde, hastaExclusivo)) {
            String codigo = (String) r[0];
            String label = (String) r[1];
            String nombre = "Certificado: " + (label != null ? label : (codigo != null ? codigo : "Otro"));
            BigDecimal total = BigDecimal.valueOf(((Number) r[3]).doubleValue()).setScale(2, RoundingMode.HALF_UP);
            filas.add(filaIngreso(nombre, ((Number) r[2]).longValue(), total));
        }

        filas.sort(Comparator.comparing((Map<String, Object> m) -> (BigDecimal) m.get("total")).reversed());
        return filas;
    }

    private static Map<String, Object> filaIngreso(String tramite, long cantidad, BigDecimal total) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tramite", tramite);
        m.put("cantidad", cantidad);
        m.put("total", total);
        return m;
    }

    private List<Map<String, Object>> tiemposDirector(LocalDateTime desde, LocalDateTime hastaExclusivo) {
        // clave = cédula director + programa → acumulador [nombre, programa, n, sumaMinutos]
        Map<String, Acumulado> grupos = new LinkedHashMap<>();

        for (Object[] r : solicitudRepository.findTiemposDecisionDirector(desde, hastaExclusivo)) {
            String cedulaDirector = (String) r[0];
            String nombreDirector = (String) r[1];
            String programa = (String) r[2];
            LocalDateTime fechaDecision = (LocalDateTime) r[3];
            LocalDateTime enRevision = (LocalDateTime) r[4];
            LocalDate fechaSolicitud = (LocalDate) r[5];

            LocalDateTime inicio = enRevision != null ? enRevision
                    : (fechaSolicitud != null ? fechaSolicitud.atStartOfDay() : null);
            if (inicio == null) continue; // sin punto de partida no hay tiempo que medir

            String clave = cedulaDirector + "|" + (programa != null ? programa : "");
            Acumulado a = grupos.computeIfAbsent(clave, k -> new Acumulado(
                    nombreDirector != null ? nombreDirector : cedulaDirector,
                    programa != null ? programa : "Sin programa"));
            a.solicitudes++;
            ZoneId zona = clock.getZone();
            a.minutos += Duration.between(inicio.atZone(zona), fechaDecision.atZone(zona)).toMinutes();
        }

        List<Map<String, Object>> resultado = new ArrayList<>();
        for (Acumulado a : grupos.values()) {
            double promedioDias = BigDecimal.valueOf(a.minutos / 1440.0 / a.solicitudes)
                    .setScale(1, RoundingMode.HALF_UP).doubleValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("director", a.director);
            m.put("programa", a.programa);
            m.put("solicitudes", a.solicitudes);
            m.put("promedioDias", promedioDias);
            resultado.add(m);
        }
        resultado.sort(Comparator.comparing((Map<String, Object> m) -> (Double) m.get("promedioDias")).reversed());
        return resultado;
    }

    private static final class Acumulado {
        final String director;
        final String programa;
        long solicitudes;
        long minutos;

        Acumulado(String director, String programa) {
            this.director = director;
            this.programa = programa;
        }
    }
}
