package com.arnaldo.tesis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CP-12 (complemento) — Sincronización del contador de usos con la TS4300 (RF-04).
 * La librería y la base de datos se sustituyen por dobles de prueba.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CP-12 · Sincronización del contador de usos con la TS4300")
class SincronizacionContadorTest {

    @Mock private LibraryService libraryService;
    @Mock private CintaDAO cintaDAO;
    @Mock private AuditoriaService auditoria;

    private SincronizacionContadorService servicio;

    @BeforeEach
    void preparar() {
        servicio = new SincronizacionContadorService(libraryService, cintaDAO, auditoria);
    }

    private static Map<String, Integer> mapa(Object... pares) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < pares.length; i += 2) m.put((String) pares[i], (Integer) pares[i + 1]);
        return m;
    }

    // ---------- Regla del máximo ----------

    @Test
    @DisplayName("Regla: toma el mayor valor, nunca disminuye y conserva el valor sin dato")
    void reglaDelMaximo() {
        assertThat(SincronizacionContadorService.contadorSincronizado(10, 12)).isEqualTo(12); // montaje externo
        assertThat(SincronizacionContadorService.contadorSincronizado(11, 11)).isEqualTo(11); // ya contado
        assertThat(SincronizacionContadorService.contadorSincronizado(11, 9)).isEqualTo(11);  // nunca baja
        assertThat(SincronizacionContadorService.contadorSincronizado(7, null)).isEqualTo(7); // sin dato
        assertThat(SincronizacionContadorService.contadorSincronizado(7, -1)).isEqualTo(7);   // dato inválido
    }

    // ---------- Escenarios de CP-12 ----------

    @Test
    @DisplayName("Montaje externo (desde la TS4300): LTOTRACE recoge el aumento")
    void montajeExterno_actualizaElContador() {
        when(libraryService.obtenerCargasPorCartucho()).thenReturn(mapa("CIN001L8", 12));
        when(cintaDAO.obtenerContadores()).thenReturn(mapa("CIN001L8", 10));
        when(cintaDAO.actualizarContadorSiEsMayor("CIN001L8", 12)).thenReturn(true);

        SincronizacionContadorService.Resultado r = servicio.sincronizar("sistema");

        assertThat(r.libreriaDisponible()).isTrue();
        assertThat(r.actualizadas()).isEqualTo(1);
        assertThat(r.cambios()).containsEntry("CIN001L8", "10 → 12");
        verify(auditoria).registrar(eq("sistema"), eq(SincronizacionContadorService.EVENTO), anyString(), isNull());
    }

    @Test
    @DisplayName("Montaje desde LTOTRACE: ya sumado al montar, no se cuenta dos veces")
    void montajeDesdeLtotrace_noSeDuplica() {
        // LTOTRACE sumó 1 al montar (11) y la librería también registra 11 cargas
        when(libraryService.obtenerCargasPorCartucho()).thenReturn(mapa("CIN001L8", 11));
        when(cintaDAO.obtenerContadores()).thenReturn(mapa("CIN001L8", 11));

        SincronizacionContadorService.Resultado r = servicio.sincronizar("sistema");

        assertThat(r.actualizadas()).isZero();
        verify(cintaDAO, never()).actualizarContadorSiEsMayor(anyString(), anyInt());
        verifyNoInteractions(auditoria);
    }

    @Test
    @DisplayName("Consultas repetidas sin montajes nuevos: el contador permanece igual")
    void consultasRepetidas_noCambianElContador() {
        when(libraryService.obtenerCargasPorCartucho()).thenReturn(mapa("CIN001L8", 12));
        when(cintaDAO.obtenerContadores())
                .thenReturn(mapa("CIN001L8", 10))    // primera consulta
                .thenReturn(mapa("CIN001L8", 12));   // segunda: ya sincronizado
        when(cintaDAO.actualizarContadorSiEsMayor("CIN001L8", 12)).thenReturn(true);

        SincronizacionContadorService.Resultado primera = servicio.sincronizar("sistema");
        SincronizacionContadorService.Resultado segunda = servicio.sincronizar("sistema");

        assertThat(primera.actualizadas()).isEqualTo(1);
        assertThat(segunda.actualizadas()).isZero();
    }

    @Test
    @DisplayName("Librería no disponible: se conserva el último valor de todos los contadores")
    void libreriaNoDisponible_conservaLosValores() {
        when(libraryService.obtenerCargasPorCartucho()).thenReturn(null);

        SincronizacionContadorService.Resultado r = servicio.sincronizar("sistema");

        assertThat(r.libreriaDisponible()).isFalse();
        verifyNoInteractions(cintaDAO);
        verifyNoInteractions(auditoria);
    }

    @Test
    @DisplayName("Cartucho no registrado en LTOTRACE: se ignora")
    void cartuchoNoRegistrado_seIgnora() {
        when(libraryService.obtenerCargasPorCartucho()).thenReturn(mapa("X86001L8", 40));
        when(cintaDAO.obtenerContadores()).thenReturn(mapa("CIN001L8", 10));

        SincronizacionContadorService.Resultado r = servicio.sincronizar("sistema");

        assertThat(r.actualizadas()).isZero();
        verify(cintaDAO, never()).actualizarContadorSiEsMayor(anyString(), anyInt());
    }

    // ---------- Lectura de la respuesta de la TS4300 ----------

    @Test
    @DisplayName("Lectura de NoLoads: acepta texto o número y omite cartuchos sin el dato")
    void lecturaDeNoLoads() throws Exception {
        String json = """
                [ {"Barcode":"cin001l8","NoLoads":"148"},
                  {"Barcode":"CIN002L8","NoLoads":11},
                  {"Barcode":"CIN003L8"},
                  {"Barcode":"CIN004L8","NoLoads":"n/d"},
                  {"Barcode":"","NoLoads":"5"} ]
                """;
        Map<String, Integer> cargas = LibraryService.leerCargas(new ObjectMapper().readTree(json));

        assertThat(cargas).containsEntry("CIN001L8", 148)
                          .containsEntry("CIN002L8", 11)
                          .hasSize(2);
    }
}
