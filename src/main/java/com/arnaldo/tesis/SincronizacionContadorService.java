package com.arnaldo.tesis;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.TreeMap;

/**
 * Sincroniza el contador de usos de cada cinta con la cantidad de cargas que registra
 * la librería TS4300 (campo NoLoads), de modo que también se contabilicen los montajes
 * realizados fuera de LTOTRACE, por ejemplo desde la interfaz web de la librería.
 *
 * Regla: contador = máximo(contador registrado, cargas informadas por la librería).
 *  - Un montaje desde LTOTRACE suma 1 al instante (CintaDAO.registrarMontaje) y la
 *    librería también lo cuenta: el máximo evita contarlo dos veces.
 *  - Si no hubo montajes nuevos, el valor no cambia.
 *  - Si la librería no responde o no informa el dato, se conserva el último valor.
 *  - El contador nunca disminuye.
 *
 * Las cintas que están fuera de la librería (armario o retiradas) no figuran en la
 * respuesta y conservan su valor hasta que vuelvan a ingresar.
 */
@Service
public class SincronizacionContadorService {

    static final String EVENTO = "SINCRONIZACION_CONTADOR";

    private final LibraryService libraryService;
    private final CintaDAO cintaDAO;
    private final AuditoriaService auditoria;

    public SincronizacionContadorService(LibraryService libraryService, CintaDAO cintaDAO,
                                         AuditoriaService auditoria) {
        this.libraryService = libraryService;
        this.cintaDAO = cintaDAO;
        this.auditoria = auditoria;
    }

    /** Resultado de una sincronización. */
    public record Resultado(boolean libreriaDisponible, int consultadas, int actualizadas,
                            Map<String, String> cambios) {
    }

    /** Valor que debe quedar en el contador: nunca disminuye ni duplica un montaje. */
    static int contadorSincronizado(int registrado, Integer cargasLibreria) {
        if (cargasLibreria == null || cargasLibreria < 0) return registrado;
        return Math.max(registrado, cargasLibreria);
    }

    /** Ejecución periódica (por defecto cada 15 minutos, la primera al minuto de iniciar). */
    @Scheduled(initialDelayString = "${lto.sincronizacion.retardo-inicial-ms:60000}",
               fixedDelayString = "${lto.sincronizacion.intervalo-ms:900000}")
    public void sincronizacionProgramada() {
        try {
            sincronizar("sistema");
        } catch (RuntimeException e) {
            System.err.println("Error en la sincronización del contador de usos: " + e.getMessage());
        }
    }

    /** Consulta la librería y actualiza los contadores que quedaron por debajo. */
    public Resultado sincronizar(String usuario) {
        Map<String, Integer> cargas = libraryService.obtenerCargasPorCartucho();
        if (cargas == null) {
            return new Resultado(false, 0, 0, Map.of());
        }
        Map<String, Integer> registrados = cintaDAO.obtenerContadores();
        if (registrados == null) {
            return new Resultado(true, cargas.size(), 0, Map.of());
        }

        Map<String, String> cambios = new TreeMap<>();
        for (Map.Entry<String, Integer> e : cargas.entrySet()) {
            Integer actual = registrados.get(e.getKey());
            if (actual == null) continue;                       // cartucho no registrado en LTOTRACE
            int nuevo = contadorSincronizado(actual, e.getValue());
            if (nuevo > actual && cintaDAO.actualizarContadorSiEsMayor(e.getKey(), nuevo)) {
                cambios.put(e.getKey(), actual + " → " + nuevo);
            }
        }

        if (!cambios.isEmpty()) {
            StringBuilder detalle = new StringBuilder("Contador de usos actualizado según la TS4300: ");
            cambios.forEach((bc, c) -> detalle.append(bc).append(" (").append(c).append("); "));
            auditoria.registrar(usuario, EVENTO, detalle.toString().trim(), null);
        }
        return new Resultado(true, cargas.size(), cambios.size(), cambios);
    }
}
