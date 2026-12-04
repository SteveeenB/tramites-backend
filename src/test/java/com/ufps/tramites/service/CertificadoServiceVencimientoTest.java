package com.ufps.tramites.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.ufps.tramites.model.SolicitudCertificado;
import com.ufps.tramites.model.TipoCertificado;
import com.ufps.tramites.model.Usuario;
import com.ufps.tramites.repository.EstudianteRepository;
import com.ufps.tramites.repository.SolicitudCertificadoRepository;
import com.ufps.tramites.repository.SolicitudRepository;
import com.ufps.tramites.repository.TipoCertificadoRepository;
import com.ufps.tramites.repository.UsuarioRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Un recibo PENDIENTE_PAGO con fechaVencimientoPago anterior a hoy está vencido:
// deja de bloquear una nueva solicitud y se marca VENCIDA al listar.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CertificadoServiceVencimientoTest {

    @Mock private SolicitudCertificadoRepository certificadoRepository;
    @Mock private TipoCertificadoRepository tipoCertificadoRepository;
    @Mock private SolicitudRepository solicitudRepository;
    @Mock private UsuarioRepository usuarioRepository;
    @Mock private EstudianteRepository estudianteRepository;
    @Mock private SincronizacionMatriculaService sincronizacionMatriculaService;
    @InjectMocks private CertificadoService certificadoService;

    private Usuario estudiante() {
        Usuario u = new Usuario();
        u.setCedula("1111");
        return u;
    }

    private TipoCertificado tipoMatricula() {
        TipoCertificado t = new TipoCertificado();
        t.setCodigo("MATRICULA");
        t.setActivo(true);
        return t;
    }

    private SolicitudCertificado recibo(String estado, LocalDate vencimiento) {
        SolicitudCertificado s = new SolicitudCertificado();
        s.setCedula("1111");
        s.setTipoCertificado("MATRICULA");
        s.setEstado(estado);
        s.setFechaVencimientoPago(vencimiento);
        s.setFechaSolicitud(LocalDate.now().minusDays(10));
        return s;
    }

    @Test
    void solicitar_conReciboVencidoPorFecha_creaNuevoYMarcaElAnteriorVencida() {
        SolicitudCertificado vencido = recibo("PENDIENTE_PAGO", LocalDate.now().minusDays(1));
        // Misma lista para ambas consultas: el marcado modifica el objeto que ve la validación.
        List<SolicitudCertificado> existentes = new ArrayList<>(List.of(vencido));
        when(certificadoRepository.findByCedulaAndEstado("1111", "PENDIENTE_PAGO")).thenReturn(existentes);
        when(certificadoRepository.findByCedulaAndTipoCertificado("1111", "MATRICULA")).thenReturn(existentes);
        when(tipoCertificadoRepository.findByCodigo("MATRICULA")).thenReturn(Optional.of(tipoMatricula()));

        assertThatCode(() -> certificadoService.solicitarCertificado(estudiante(), "MATRICULA", "DIGITAL", null))
                .doesNotThrowAnyException();

        assertThat(vencido.getEstado()).isEqualTo("VENCIDA");
        ArgumentCaptor<SolicitudCertificado> nuevo = ArgumentCaptor.forClass(SolicitudCertificado.class);
        verify(certificadoRepository).save(nuevo.capture());
        assertThat(nuevo.getValue().getEstado()).isEqualTo("PENDIENTE_PAGO");
    }

    @Test
    void solicitar_conReciboVigente_lanzaIllegalStateException() {
        SolicitudCertificado vigente = recibo("PENDIENTE_PAGO", LocalDate.now().plusDays(2));
        List<SolicitudCertificado> existentes = new ArrayList<>(List.of(vigente));
        when(certificadoRepository.findByCedulaAndEstado("1111", "PENDIENTE_PAGO")).thenReturn(existentes);
        when(certificadoRepository.findByCedulaAndTipoCertificado("1111", "MATRICULA")).thenReturn(existentes);
        when(tipoCertificadoRepository.findByCodigo("MATRICULA")).thenReturn(Optional.of(tipoMatricula()));

        assertThatThrownBy(() -> certificadoService.solicitarCertificado(estudiante(), "MATRICULA", "DIGITAL", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("solicitud vigente");

        assertThat(vigente.getEstado()).isEqualTo("PENDIENTE_PAGO");
    }

    @Test
    void listar_reciboVencidoPorFecha_quedaVencidoYSeGuarda() {
        SolicitudCertificado vencido = recibo("PENDIENTE_PAGO", LocalDate.now().minusDays(3));
        SolicitudCertificado vigente = recibo("PENDIENTE_PAGO", LocalDate.now().plusDays(1));
        when(certificadoRepository.findByCedula("1111")).thenReturn(List.of(vencido, vigente));
        when(tipoCertificadoRepository.findByCodigo("MATRICULA")).thenReturn(Optional.of(tipoMatricula()));

        List<java.util.Map<String, Object>> lista = certificadoService.obtenerCertificadosPorCedula("1111");

        assertThat(lista).hasSize(2);
        assertThat(vencido.getEstado()).isEqualTo("VENCIDA");
        assertThat(vigente.getEstado()).isEqualTo("PENDIENTE_PAGO");
        verify(certificadoRepository).saveAll(any());
    }

    @Test
    void pagar_reciboVencido_sigueFallandoConElErrorExistente() {
        SolicitudCertificado vencido = recibo("VENCIDA", LocalDate.now().minusDays(1));
        vencido.setId(42L);
        when(certificadoRepository.findById(42L)).thenReturn(Optional.of(vencido));

        assertThatThrownBy(() -> certificadoService.simularPago(42L, "1111"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no está pendiente de pago")
                .hasMessageContaining("VENCIDA");
    }
}
