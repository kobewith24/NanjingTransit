CREATE TABLE IF NOT EXISTS transit_observation (
  id BIGINT NOT NULL AUTO_INCREMENT,
  kind VARCHAR(8) NOT NULL,
  line_name VARCHAR(160) NOT NULL,
  from_stop VARCHAR(160) NOT NULL,
  to_stop VARCHAR(160) NOT NULL DEFAULT '',
  direction VARCHAR(160) NOT NULL,
  epoch_second BIGINT NOT NULL,
  nanos INT NOT NULL,
  seconds INT NOT NULL,
  bucket BIGINT GENERATED ALWAYS AS (FLOOR(epoch_second / 600)) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uq_sample (kind,line_name,from_stop,to_stop,direction,bucket),
  KEY ix_restore (epoch_second),
  CHECK (kind IN ('wait','ride','headway')),
  CHECK (seconds BETWEEN 0 AND 10800),
  CHECK (nanos BETWEEN 0 AND 999999999)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
