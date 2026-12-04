package com.ufps.tramites.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.ufps.tramites.repository.PagoRepository;
import com.ufps.tramites.repository.SolicitudCertificadoRepository;
import com.ufps.tramites.repository.SolicitudRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Reportes ("solicitudesActivas") y la tarjeta "En Proceso" de la bandeja de
// Posgrados deben contar lo mismo: ambos usan TIPOS_POSGRADOS y
// ESTADOS_ACTIVOS_POSGRADOS de SolicitudService.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReporteBandejaConsistenciaTest {

    @Mock private SolicitudRepository solicitudRepository;
    @Mock private PagoRepository pagoRepository;
    @Mock private SolicitudCertificadoRepository certificadoRepository;
    @InjectMocks private SolicitudService solicitudService;

    @Test
    void reportesYBandejaPosgrados_consultanConLaMismaConstante() {
        solicitudService.getBandejaPosgrados();
        ReporteService reportes = new ReporteService(solicitudRepository, pagoRepository, certificadoRepository,
                Clock.systemDefaultZone());
        reportes.generarResumen(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        verify(solicitudRepository, times(2)).countByTipoInAndEstadoIn(
                eq(List.of("TERMINACION_MATERIAS", "GRADO")), eq(Set.of("APROBADA_DIRECTOR")));
    }
}
