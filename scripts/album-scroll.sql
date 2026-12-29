-- One P0RegressionTest#indexedScroll invocation per trace. Reject missing or mixed runs.
-- Capture sched_switch and sched_waking. R and R+ are runnable, not on a CPU.
WITH markers AS (
    SELECT t.upid, l.ts, substr(l.msg, instr(l.msg, ' motion=') + 8) AS suffix
    FROM android_logs l JOIN thread t USING (utid)
    WHERE l.tag = 'P0Bench' AND l.msg GLOB 'frames=* motion=*'
), target AS (
    SELECT upid, ts AS finished, substr(suffix, 1, instr(suffix || ' ', ' ') - 1) AS motion
    FROM markers WHERE (SELECT count(*) FROM markers) = 1
), work AS MATERIALIZED (
    SELECT s.id, s.ts, s.dur, s.name, t.utid, t.is_main_thread AS main, t.name AS thread
    FROM slice s JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid) JOIN target USING (upid)
    WHERE s.dur > 0 AND s.ts < finished
        AND motion IN ('short', 'fixed', 'long', 'fixedLong')
), bounds AS (
    SELECT min(ts) AS firstScroll, max(ts + dur) AS lastScroll
    FROM work WHERE main AND name = 'RV Scroll'
), active AS MATERIALIZED (
    SELECT w.* FROM work w, bounds
    WHERE w.ts < lastScroll AND w.ts + w.dur > firstScroll
), frames AS (
    SELECT * FROM active
    WHERE (main AND name GLOB 'Choreographer#doFrame [0-9]*')
        OR (thread = 'RenderThread' AND name GLOB 'DrawFrames *')
), states AS MATERIALIZED (
    SELECT s.ts, s.dur, s.utid, s.state
    FROM thread_state s JOIN thread t USING (utid) JOIN target USING (upid)
    WHERE s.dur > 0 AND (t.is_main_thread OR t.name = 'RenderThread')
), overlaps AS (
    SELECT f.id, f.main, f.dur, s.state,
           min(s.ts + s.dur, f.ts + f.dur) - max(s.ts, f.ts) AS ns
    FROM frames f JOIN states s USING (utid)
    WHERE s.ts < f.ts + f.dur AND s.ts + s.dur > f.ts
), timing AS (
    SELECT id, main, dur,
           sum(CASE WHEN state = 'Running' THEN ns ELSE 0 END) AS running,
           sum(CASE WHEN state IN ('R', 'R+') THEN ns ELSE 0 END) AS queued
    FROM overlaps GROUP BY id, main, dur
    HAVING sum(ns) = dur
)
SELECT
    sum(main) AS uiFrames, count(*) - sum(main) AS renderFrames,
    cast(percentile(dur, 95) FILTER (WHERE main) / 1000 AS INT) AS uiP95Us,
    cast(percentile(running, 95) FILTER (WHERE main) / 1000 AS INT) AS uiCpuP95Us,
    cast(percentile(dur, 95) FILTER (WHERE NOT main) / 1000 AS INT) AS renderP95Us,
    cast(percentile(running, 95) FILTER (WHERE NOT main) / 1000 AS INT) AS renderCpuP95Us,
    (SELECT count(*) FROM active WHERE main AND name = 'RV OnBindView') AS binds,
    (SELECT cast(percentile(dur, 95) / 1000 AS INT) FROM active
     WHERE main AND name = 'RV OnBindView') AS bindP95Us,
    (SELECT count(*) FROM active WHERE main AND name = 'RV CreateView') AS creates,
    (SELECT count(*) FROM active WHERE main AND name = 'RV Scroll') AS scrolls,
    (SELECT motion FROM target) AS motion,
    cast(percentile(queued, 95) FILTER (WHERE main) / 1000 AS INT) AS uiQueueP95Us,
    cast(percentile(queued, 95) FILTER (WHERE NOT main) / 1000 AS INT) AS renderQueueP95Us,
    cast(percentile(dur - running - queued, 95) FILTER (WHERE main) / 1000 AS INT) AS uiOtherP95Us,
    cast(percentile(dur - running - queued, 95) FILTER (WHERE NOT main) / 1000 AS INT) AS renderOtherP95Us,
    (SELECT cast(percentile(dur, 95) / 1000 AS INT) FROM active
     WHERE main AND name = 'postAndWait') AS renderWaitP95Us,
    (SELECT count(*) FROM active WHERE thread GLOB 'glide*' AND name = 'decodeBitmap') AS bitmapDecodes
FROM timing
-- Do not silently drop frames whose scheduler data is missing.
HAVING count(*) = (SELECT count(*) FROM frames) AND sum(main) BETWEEN 1 AND count(*) - 1;
