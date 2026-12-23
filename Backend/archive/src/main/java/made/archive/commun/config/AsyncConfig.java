package made.archive.commun.config;

import java.util.concurrent.Executor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Deux exécuteurs @Async distincts :
 *   - l'exécuteur par défaut (getAsyncExecutor) pour les traitements liés aux preuves et aux exports :
 *     HorodatageService.horodaterApresUpload — appel TSA (timeout 5s, voir sa Javadoc), déclenché à CHAQUE document
 *     archivé —, contrôle d'intégrité à la demande, export ZIP, procès-verbaux ;
 *   - "ollamaExecutor", réservé à RegexGenerationService : un appel Ollama dure des minutes sur CPU, et mille types
 *     nouveaux ne doivent jamais occuper les threads de l'horodatage. Ollama ne traite de toute façon que peu
 *     d'appels à la fois : peu de threads, une file plus longue, et une tâche refusée (file pleine) n'est pas perdue,
 *     le type reste « sans regex » et la reprise différée (RegexGenerationRetryScheduler) le reprend.
 */
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer
{
    @Override
    public Executor getAsyncExecutor()
    {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("async-");
        executor.initialize();
        return executor;
    }

    /** Génération de regex par Ollama (voir RegexGenerationService) — isolée des autres traitements asynchrones. */
    @Bean(name = "ollamaExecutor")
    public ThreadPoolTaskExecutor ollamaExecutor(@Value("${ollama.pool.threads:1}") int threads,
                                                 @Value("${ollama.pool.file:200}") int file)
    {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(file);
        executor.setThreadNamePrefix("ollama-");
        executor.initialize();
        return executor;
    }
}
