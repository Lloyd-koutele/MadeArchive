package made.archive.commun.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import made.archive.integrite.service.HorodatageService;
import made.archive.ocr.service.RegexGenerationService;

/** La génération de regex (Ollama) ne doit jamais occuper les threads de l'horodatage. */
class AsyncConfigTest
{
    @Test
    void toutesLesTachesAsyncDeRegexUtilisentLExecuteurDedieAOllama()
    {
        long asynchrones = Arrays.stream(RegexGenerationService.class.getDeclaredMethods())
            .filter(m -> m.isAnnotationPresent(Async.class))
            .peek(m -> assertThat(m.getAnnotation(Async.class).value())
                .as("exécuteur de %s", m.getName()).isEqualTo("ollamaExecutor"))
            .count();
        assertThat(asynchrones).isEqualTo(3);
    }

    @Test
    void lHorodatageResteSurLExecuteurParDefaut() throws Exception
    {
        Method m = Arrays.stream(HorodatageService.class.getDeclaredMethods())
            .filter(x -> x.getName().equals("horodaterApresUpload")).findFirst().orElseThrow();
        assertThat(m.getAnnotation(Async.class)).isNotNull();
        assertThat(m.getAnnotation(Async.class).value()).isEmpty();
    }

    @Test
    void ollamaSaturé_neBloquePasLExecuteurParDefaut() throws Exception
    {
        AsyncConfig config = new AsyncConfig();
        ThreadPoolTaskExecutor ollama = config.ollamaExecutor(1, 1);
        ThreadPoolTaskExecutor parDefaut = (ThreadPoolTaskExecutor) config.getAsyncExecutor();
        try
        {
            CountDownLatch bloque = new CountDownLatch(1);
            ollama.execute(() -> attendre(bloque));      // occupe l'unique thread
            ollama.execute(() -> attendre(bloque));      // remplit la file
            org.junit.jupiter.api.Assertions.assertThrows(RejectedExecutionException.class, () -> ollama.execute(() -> { }));

            CountDownLatch horodate = new CountDownLatch(1);
            parDefaut.execute(horodate::countDown);
            assertThat(horodate.await(2, TimeUnit.SECONDS)).as("l'horodatage passe malgré Ollama saturé").isTrue();
            bloque.countDown();
        }
        finally
        {
            ollama.shutdown();
            parDefaut.shutdown();
        }
    }

    private static void attendre(CountDownLatch l)
    {
        try { l.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
