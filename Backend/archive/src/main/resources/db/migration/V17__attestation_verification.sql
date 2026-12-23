-- Vérification d'intégrité faite juste avant l'émission d'une attestation d'archivage : date et résultat
-- (CONFORME, ou DEGRADE si aucune preuve indépendante n'était consultable). Nulles pour les attestations
-- émises avant l'introduction de ce contrôle (elles expirent au bout de 2 jours).
ALTER TABLE attestations ADD COLUMN verifie_le timestamp(6) without time zone;
ALTER TABLE attestations ADD COLUMN verdict_verification varchar(20);
