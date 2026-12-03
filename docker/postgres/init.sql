-- Database-per-service: each service owns its own database and user, and never reads the other's tables.
-- They talk through APIs and Kafka events instead. Local dev passwords only.
CREATE USER ledger WITH PASSWORD 'ledger';
CREATE DATABASE ledger OWNER ledger;

CREATE USER recon WITH PASSWORD 'recon';
CREATE DATABASE recon OWNER recon;
