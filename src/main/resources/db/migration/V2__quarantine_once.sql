-- Quarentena idempotente: a reentrega do mesmo ce-source e ce-id não duplica a linha.
-- md5: o texto cru pode passar do limite de linha do índice btree. Sem ce-id (NULL) não há como reconhecer
-- a repetição, e cada entrega fica.
CREATE UNIQUE INDEX quarantine_once ON quarantine (subject, md5(ce_source), md5(ce_id));
