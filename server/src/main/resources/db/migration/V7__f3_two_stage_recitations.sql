ALTER TABLE recitation
    ADD COLUMN f3_flow VARCHAR(8),
    ADD COLUMN challenge_sealed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN supplement_body MEDIUMTEXT,
    ADD CONSTRAINT ck_recitation_f3_flow CHECK (f3_flow IS NULL OR f3_flow = 'F3_V02'),
    ADD CONSTRAINT ck_recitation_challenge_sealed CHECK (
        NOT challenge_sealed OR (f3_flow = 'F3_V02' AND mode = 'CHALLENGE')
    );
