-- One P0RegressionTest#indexedScroll invocation per trace. Use P0Bench for the process only.
-- Limit the window to RecyclerView scrolls so the initial album load is excluded.
WITH target AS (
    SELECT DISTINCT t.upid
    FROM android_logs l JOIN thread t USING (utid)
    WHERE l.tag = 'P0Bench' AND l.msg GLOB 'frames=* motion=short *'
), work AS MATERIALIZED (
    SELECT s.id, s.ts, s.dur, s.name, t.utid, t.is_main_thread AS main, t.name AS thread
    FROM slice s JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid) JOIN target USING (upid)
    WHERE s.dur > 0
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
), cpu AS MATERIALIZED (
    SELECT s.ts, s.dur, s.utid
    FROM sched_slice s JOIN thread t USING (utid) JOIN target USING (upid)
    WHERE s.dur > 0 AND (t.is_main_thread OR t.name = 'RenderThread')
), timing AS (
    SELECT f.id, f.main, f.dur,
           sum(min(s.ts + s.dur, f.ts + f.dur) - max(s.ts, f.ts)) AS running
    FROM frames f JOIN cpu s USING (utid)
    WHERE s.ts < f.ts + f.dur AND s.ts + s.dur > f.ts
    GROUP BY f.id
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
    (SELECT count(*) FROM active WHERE main AND name = 'RV Scroll') AS scrolls
FROM timing;
