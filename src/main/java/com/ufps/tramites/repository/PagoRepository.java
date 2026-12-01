package com.ufps.tramites.repository;

import com.ufps.tramites.model.Pago;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PagoRepository extends JpaRepository<Pago, Long> {
    Optional<Pago> findByReferencia(String referencia);
    List<Pago> findBySolicitudId(Long solicitudId);
    Optional<Pago> findBySolicitudIdAndTipoPago(Long solicitudId, String tipoPago);
    List<Pago> findByCedulaEstudiante(String cedula);

    /**
     * Reportes: [tipoPago, cantidad, sumaCentavos] de pagos APROBADO creados en
     * [desde, hastaExclusivo). Se usa fechaCreacion porque fechaActualizacion
     * cambia con cada reenvío del webhook de Wompi (hallazgo #30). Excluye
     * CERTIFICADO: esos ingresos se toman de tp_solicitud_certificado para no
     * contarlos dos veces (ver ReporteService).
     */
    @Query("""
           SELECT p.tipoPago, COUNT(p), COALESCE(SUM(p.montoCentavos), 0)
           FROM Pago p
           WHERE p.estado = 'APROBADO'
             AND (p.tipoPago IS NULL OR p.tipoPago <> 'CERTIFICADO')
             AND p.fechaCreacion >= :desde AND p.fechaCreacion < :hastaExclusivo
           GROUP BY p.tipoPago
           """)
    List<Object[]> sumarAprobadosPorTipo(@Param("desde") LocalDateTime desde,
                                         @Param("hastaExclusivo") LocalDateTime hastaExclusivo);
}