-- Başlatılmamış havaleler birkaç saniyede bir aranır; normalde bu index boştur.
CREATE INDEX transfer_unstarted ON transfer (created_at) WHERE NOT workflow_started;
