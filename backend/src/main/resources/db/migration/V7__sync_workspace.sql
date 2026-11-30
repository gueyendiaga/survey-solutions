-- Workspace HQ d'où proviennent les données importées. Une version n'est considérée comme
-- synchronisée que pour le workspace qui l'a importée : un même questionnaire présent dans deux
-- workspaces est réimporté plutôt que d'afficher les données de l'autre.
ALTER TABLE sync_run ADD COLUMN workspace TEXT;

-- Les imports existants viennent du workspace configuré jusqu'ici.
UPDATE sync_run SET workspace = NULLIF('${configured-workspace}', '');

DROP INDEX sync_run_questionnaire_idx;
CREATE INDEX sync_run_questionnaire_idx ON sync_run (questionnaire_id, version, workspace, started_at DESC);
