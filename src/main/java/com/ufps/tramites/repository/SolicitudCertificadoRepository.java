package com.ufps.tramites.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.ufps.tramites.model.SolicitudCertificado;

@Repository
public interface SolicitudCertificadoRepository extends JpaRepository<SolicitudCertificado, Long> {

    List<SolicitudCertificado> findByCedula(String cedula);

    List<SolicitudCertificado> findByCedulaAndEstado(String cedula, String estado);

    List<SolicitudCertificado> findByCedulaAndTipoCertificado(String cedula, String tipoCertificado);

    List<SolicitudCertificado> findByEstado(String estado);

    /**
     * Solicitudes físicas que la dependencia debe gestionar (imprimir / entregar).
     * Se hace JOIN lógico por código contra tipo_certificado.
     * Filtra por id de la entidad Dependencia (refactor del Bloque 1).
     */
    @Query("""
           SELECT s FROM SolicitudCertificado s
           WHERE s.modalidadEnvio = 'FISICA'
             AND (:estado IS NULL OR s.estado = :estado)
           ORDER BY s.fechaSolicitud DESC, s.id DESC
           """)
    List<SolicitudCertificado> findBandejaPosgradosFisico(@Param("estado") String estado);

    // FIX TP-200 (Johan Bueno, 07/10/2026): bandeja de Posgrados sobre
    // certificados que incluye los digitales (modalidadEnvio=DIGITAL) y
    // permite filtrar por identificación del estudiante (CP-042).
    @Query("""
           SELECT s FROM SolicitudCertificado s
           WHERE (:estado IS NULL OR s.estado = :estado)
             AND (:cedula IS NULL OR s.cedula LIKE CONCAT('%', :cedula, '%'))
           ORDER BY s.fechaSolicitud DESC, s.id DESC
           """)
    List<SolicitudCertificado> findBandejaPosgrados(@Param("estado") String estado,
                                                    @Param("cedula") String cedula);

    // ── Reportes de gestión (ReporteService) ──────────────────────────────
    @Query("""
           SELECT COUNT(s) FROM SolicitudCertificado s
           WHERE s.fechaGeneracion >= :desde AND s.fechaGeneracion < :hastaExclusivo
           """)
    long contarGenerados(@Param("desde") LocalDateTime desde,
                         @Param("hastaExclusivo") LocalDateTime hastaExclusivo);

    /** [codigoTipo, labelTipo, cantidad, sumaCosto] de certificados pagados en [desde, hastaExclusivo). */
    @Query("""
           SELECT s.tipoCertificado, t.label, COUNT(s), COALESCE(SUM(s.costo), 0)
           FROM SolicitudCertificado s
           LEFT JOIN TipoCertificado t ON t.codigo = s.tipoCertificado
           WHERE s.estado IN :estadosPagados
             AND s.fechaPago >= :desde AND s.fechaPago < :hastaExclusivo
           GROUP BY s.tipoCertificado, t.label
           """)
    List<Object[]> sumarPagadosPorTipo(@Param("estadosPagados") Collection<String> estadosPagados,
                                       @Param("desde") LocalDateTime desde,
                                       @Param("hastaExclusivo") LocalDateTime hastaExclusivo);
}
