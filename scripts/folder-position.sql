-- One FolderPositionUiTest frame or frameMiss per trace. Milestones start at PRE_ON_CREATE.
-- A target visible during pre-draw can still miss the display. Match the exact surface token
-- and the display frame that presented it, for the grid and the Glide image separately.
WITH ui AS (
    SELECT t.utid, s.ts, s.dur, s.name
    FROM slice s
    JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid)
    WHERE t.is_main_thread AND
        (s.name GLOB 'LGPosition.*' OR s.name GLOB 'Choreographer#doFrame [0-9]*')
), run AS (
    SELECT o.utid, t.upid, o.ts AS start, l.ts AS ready, a.ts AS applied
    FROM ui o JOIN ui a USING (utid) JOIN thread t USING (utid)
    JOIN android_logs l USING (utid)
    WHERE o.name = 'LGPosition.open' AND a.name = 'LGPosition.apply'
        AND l.tag = 'FolderPerf' AND l.msg GLOB 'items=100000 *'
        AND l.ts BETWEEN o.ts AND a.ts
        AND (SELECT count(*) FROM ui WHERE name = 'LGPosition.open') = 1
        AND (SELECT count(*) FROM ui WHERE name = 'LGPosition.apply') = 1
), candidates AS (
    SELECT m.name AS marker, f.ts AS ui_start, f.dur AS ui_ns, m.ts AS marked, a.surface_frame_token,
        a.display_frame_token, a.present_type AS surface_status
    FROM run r JOIN ui m USING (utid) JOIN ui f USING (utid)
    JOIN actual_frame_timeline_slice a
      ON a.upid = r.upid AND f.name = 'Choreographer#doFrame ' || a.surface_frame_token
    WHERE m.name IN ('LGPosition.grid', 'LGPosition.image') AND m.ts >= r.applied
        AND f.dur > 0 AND f.ts <= m.ts AND m.ts < f.ts + f.dur
        AND a.layer_name GLOB '*FolderViewActivity#*'
), shown AS (
    SELECT c.*, d.ts + d.dur AS presented, d.present_type AS display_status,
        row_number() OVER (PARTITION BY marker ORDER BY d.ts + d.dur, marked) AS n
    FROM candidates c JOIN actual_frame_timeline_slice d USING (display_frame_token)
    WHERE d.surface_frame_token IS NULL AND d.dur > 0 AND d.ts + d.dur > c.marked
        AND c.surface_status != 'Dropped Frame' AND d.present_type != 'Dropped Frame'
), grid_work AS (
    SELECT s.name, s.dur
    FROM run r JOIN thread_track tt ON tt.utid = r.utid
    JOIN slice s ON s.track_id = tt.id
    JOIN shown g ON g.marker = 'LGPosition.grid' AND g.n = 1
    WHERE s.dur > 0 AND s.ts >= g.ui_start AND s.ts + s.dur <= g.ui_start + g.ui_ns
        AND s.name IN ('RV OnLayout', 'RV OnBindView', 'RV CreateView', 'postAndWait')
), render AS (
    SELECT s.dur
    FROM run r JOIN thread t ON t.upid = r.upid
    JOIN thread_track tt ON tt.utid = t.utid JOIN slice s ON s.track_id = tt.id
    JOIN shown g ON g.marker = 'LGPosition.grid' AND g.n = 1
    WHERE s.name = 'DrawFrames ' || g.surface_frame_token AND s.dur > 0
)
SELECT
    round((r.ready - r.start) / 1e6, 3) AS readyMs,
    round((r.applied - r.ready) / 1e6, 3) AS readyToApplyMs,
    round((g.presented - r.applied) / 1e6, 3) AS applyToGridMs,
    round((i.presented - r.applied) / 1e6, 3) AS applyToImageMs,
    round((i.presented - g.presented) / 1e6, 3) AS gridToImageMs,
    round((i.presented - r.ready) / 1e6, 3) AS readyToImageMs,
    round((i.presented - r.start) / 1e6, 3) AS openToImageMs,
    round(g.ui_ns / 1e6, 3) AS gridMainMs,
    round(i.ui_ns / 1e6, 3) AS imageMainMs,
    g.surface_status = 'Late Present' AS gridAppLate,
    i.surface_status = 'Late Present' AS imageAppLate,
    i.display_status = 'Late Present' AS imageDisplayLate,
    (SELECT count(*) FROM candidates WHERE marker = 'LGPosition.image'
        AND surface_status = 'Dropped Frame' AND marked < i.marked) AS imageDrops,
    round((SELECT sum(dur) FROM grid_work WHERE name = 'RV OnLayout') / 1e6, 3) AS gridLayoutMs,
    round((SELECT sum(dur) FROM grid_work WHERE name = 'RV OnBindView') / 1e6, 3) AS gridBindMs,
    (SELECT count(*) FROM grid_work WHERE name = 'RV OnBindView') AS gridBinds,
    (SELECT count(*) FROM grid_work WHERE name = 'RV CreateView') AS gridCreates,
    round((SELECT sum(dur) FROM grid_work WHERE name = 'postAndWait') / 1e6, 3) AS gridWaitMs,
    round((SELECT sum(dur) FROM render) / 1e6, 3) AS gridRenderMs,
    round((SELECT sum(dur) FROM grid_work WHERE name = 'RV CreateView') / 1e6, 3) AS gridCreateMs,
    (SELECT count(*) FROM slice s JOIN thread_track tt ON tt.id = s.track_id
     WHERE tt.utid = r.utid AND s.ts BETWEEN r.ready AND r.applied
         AND s.name = 'RV CreateView') AS beforeApplyCreates
FROM run r JOIN shown g ON g.marker = 'LGPosition.grid' AND g.n = 1
           JOIN shown i ON i.marker = 'LGPosition.image' AND i.n = 1
WHERE i.presented >= g.presented AND (SELECT count(*) FROM run) = 1;
