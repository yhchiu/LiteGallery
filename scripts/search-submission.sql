-- One manual home submission per trace. SearchPerf uses elapsedRealtime in ms.
-- Keep pre-create waits separate from inflation and the eventual first thumbnail.
WITH markers AS (
    SELECT l.utid, CAST(substr(l.msg, 5, instr(l.msg, ' ') - 5) AS INT) * 1000000 AS submitted,
           CAST(substr(l.msg, instr(l.msg, 'createMs=') + 9) AS INT) * 1000000 AS lead
    FROM android_logs l JOIN thread t USING (utid)
    WHERE t.is_main_thread AND l.tag = 'SearchPerf' AND l.msg GLOB 'run=* createMs=*'
), milestones AS (
    SELECT m.utid, m.submitted, m.submitted + m.lead AS created,
           (SELECT min(l.ts) FROM android_logs l WHERE l.utid = m.utid AND l.tag = 'SearchPerf'
               AND l.msg GLOB '* homeFirstMs=*' AND l.ts >= m.submitted) AS first_batch,
           (SELECT min(l.ts) FROM android_logs l WHERE l.utid = m.utid AND l.tag = 'SearchPerf'
               AND l.msg GLOB 'run=* homeThumbPreDrawMs=*' AND l.ts >= m.submitted) AS thumb,
           (SELECT min(l.ts) FROM android_logs l WHERE l.utid = m.utid AND l.tag = 'SearchPerf'
               AND l.msg GLOB 'readMs=* readyMs=*' AND l.ts >= m.submitted) AS ready
    FROM markers m WHERE (SELECT count(*) FROM markers) = 1
), work AS (
    SELECT s.ts, s.dur, s.name, w.submitted, w.created, w.first_batch
    FROM milestones w JOIN thread_track tt USING (utid) JOIN slice s ON s.track_id = tt.id
    WHERE s.dur > 0 AND s.ts + s.dur > w.submitted AND s.ts < w.thumb
)
SELECT (created - submitted) / 1000000 AS createMs,
    (SELECT min(ts - submitted) FROM work WHERE name = 'activityStart') / 1000000 AS activityStartMs,
    (SELECT sum(min(ts+dur, created) - max(ts, submitted)) FROM work
        WHERE ts < created AND name = 'binder transaction') / 1000000 AS binderMs,
    (SELECT sum(min(s.ts+s.dur, w.created) - max(s.ts, w.submitted)) FROM sched_slice s
        WHERE s.utid = w.utid AND s.dur > 0 AND s.ts < w.created AND s.ts+s.dur > w.submitted) / 1000000 AS leadCpuMs,
    (SELECT max(dur) FROM work WHERE name = 'inflate' AND ts >= created AND ts < first_batch) / 1000000 AS inflateMs,
    (SELECT sum(dur) FROM work WHERE name = 'com.google.android.material.chip.Chip'
        AND ts >= created AND ts < first_batch) / 1000000 AS chipsBeforeBatchMs,
    (SELECT sum(dur) FROM work WHERE name = 'com.google.android.material.chip.Chip'
        AND ts >= created) / 1000000 AS chipsBeforeThumbMs,
    (first_batch - submitted) / 1000000 AS firstLogMs,
    (thumb - submitted) / 1000000 AS thumbLogMs,
    -- First main-thread traversal after the batch. This does not measure presentation.
    (SELECT min(ts - submitted) FROM work WHERE name = 'traversal' AND ts >= first_batch) / 1000000 AS traversalStartMs,
    (SELECT ts + dur - submitted FROM work WHERE name = 'traversal' AND ts >= first_batch
        ORDER BY ts LIMIT 1) / 1000000 AS traversalEndMs,
    (ready - submitted) / 1000000 AS readyLogMs
FROM milestones w;
