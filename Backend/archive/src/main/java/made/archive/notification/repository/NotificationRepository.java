package made.archive.notification.repository;

import made.archive.notification.entite.Notification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, Long>
{
    List<Notification> findByUserIdOrderByCreateAtDesc(UUID userId);

    List<Notification> findByUserIdAndIsReadFalseOrderByCreateAtDesc(UUID userId);

    long countByUserIdAndIsReadFalse(UUID userId);

    boolean existsByUserIdAndTypeAndIsReadFalse(UUID userId, made.archive.notification.entite.NotificationType type);
}
