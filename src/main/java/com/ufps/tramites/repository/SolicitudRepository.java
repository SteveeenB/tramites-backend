package com.ufps.tramites.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.ufps.tramites.model.Solicitud;

@Repository
public interface SolicitudRepository extends JpaRepository<Solicitud, Long> {

    List<Solicitud> findByTipo(String tipo);

    List<Solicitud> findByCedula(String cedula);

    Optional<Solicitud> findFirstByCedulaAndTipo(String cedula, String tipo);

    Optional<Solicitud> findFirstByCedulaAndTipoOrderByIdDesc(String cedula, String tipo);

    List<Solicitud> findByCedulaInAndTipo(List<String> cedulas, String tipo);

    List<Solicitud> findByEstado(String estado);

    List<Solicitud> findByTipoAndEstado(String tipo, String estado);

    // ── Nuevo para bandeja de grado (TP-45) ────────────────────────────────
    @Query("SELECT s FROM Solicitud s WHERE s.tipo = 'GRADO' AND s.estado = :estado ORDER BY s.fechaSolicitud DESC")
    List<Solicitud> findGradoByEstado(@Param("estado") String estado);

    @Query("SELECT s FROM Solicitud s WHERE s.tipo = 'GRADO' ORDER BY s.fechaSolicitud DESC")
    List<Solicitud> findAllGrado();

    // ── Reportes de gestión (ReporteService) ──────────────────────────────
    long countByTipoInAndEstadoIn(Collection<String> tipos, Collection<String> estados);

    long countByTipoAndFechaSolicitudBetween(String tipo, LocalDate desde, LocalDate hasta);

    /**
     * Fila por solicitud decidida en [desde, hastaExclusivo): cédula del director,
     * nombre del director, programa del estudiante (FK estudiante y, si falta,
     * el programa del Usuario por cédula), fechaDecision, fechaEnRevision y
     * fechaSolicitud. Solo trae esas columnas; el promedio se calcula en Java
     * porque la resta de fechas no es portable entre MySQL y H2.
     */
    @Query("""
           SELECT s.cedulaDirector, d.nombreCompleto, COALESCE(pe.nombre, pu.nombre),
                  s.fechaDecision, s.fechaEnRevision, s.fechaSolicitud
           FROM Solicitud s
           LEFT JOIN s.estudiante e
           LEFT JOIN e.programa pe
           LEFT JOIN Usuario u ON u.cedula = s.cedula
           LEFT JOIN u.programaAcademico pu
           LEFT JOIN Usuario d ON d.cedula = s.cedulaDirector
           WHERE s.cedulaDirector IS NOT NULL
             AND s.fechaDecision >= :desde AND s.fechaDecision < :hastaExclusivo
           """)
    List<Object[]> findTiemposDecisionDirector(@Param("desde") LocalDateTime desde,
                                               @Param("hastaExclusivo") LocalDateTime hastaExclusivo);
}

