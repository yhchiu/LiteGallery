-- Run on a single test invocation. Times use the submit click's elapsedRealtime origin.
-- Select the results layer explicitly. One frame may also carry the outgoing home layer.
WITH marker AS (
    SELECT l.ts AS thumb, t.upid,
           CAST(substr(l.msg, 5, instr(l.msg, ' ') - 5) AS INT) * 1000000 AS origin
    FROM android_logs l JOIN thread t USING (utid)
    WHERE t.is_main_thread AND l.tag = 'SearchPerf' AND l.msg GLOB 'run=* homeThumbPreDrawMs=*'
), work AS (
    SELECT s.ts, s.dur, s.name, t.name AS thread, t.is_main_thread AS main,
           m.thumb, m.origin, m.upid, t.utid
    FROM slice s JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid) JOIN marker m USING (upid)
    WHERE s.ts BETWEEN m.origin AND m.thumb AND s.dur > 0
), longest AS (
    SELECT ts, dur, utid, origin, thumb FROM work
    WHERE main AND name GLOB 'Choreographer#doFrame [0-9]*'
    ORDER BY dur DESC LIMIT 1
), cpu AS (
    SELECT sum(min(s.ts + s.dur, l.ts + l.dur) - max(s.ts, l.ts)) AS running
    FROM longest l JOIN sched_slice s USING (utid)
    WHERE s.dur > 0 AND s.ts < l.ts + l.dur AND s.ts + s.dur > l.ts
), app_frame AS (
    SELECT a.display_frame_token, a.present_type, w.origin, w.thumb, w.dur
    FROM work w JOIN actual_frame_timeline_slice a
      ON a.upid = w.upid AND w.name = 'Choreographer#doFrame ' || a.surface_frame_token
    WHERE w.main AND w.thumb < w.ts + w.dur AND a.layer_name GLOB '*GlobalSearchResultsActivity#*'
      AND a.present_type != 'Dropped Frame'
)
SELECT
    (f.thumb - f.origin) / 1000000 AS preDrawMs,
    (d.ts + d.dur - f.origin) / 1000000 AS displayMs,
    (d.ts + d.dur - f.thumb) / 1000000 AS afterPreDrawMs,
    f.present_type = 'Late Present' AS appLate,
    d.present_type = 'Late Present' AS displayLate,
    f.dur / 1000000 AS thumbFrameMs,
    (SELECT dur FROM longest) / 1000000 AS longestUiMs,
    (SELECT running FROM cpu) / 1000000 AS longestUiCpuMs,
    (SELECT sum(min(s.ts + s.dur, l.thumb) - max(s.ts, l.origin))
       FROM longest l JOIN sched_slice s USING (utid)
       WHERE s.dur > 0 AND s.ts < l.thumb AND s.ts + s.dur > l.origin) / 1000000 AS uiCpuBeforePreDrawMs,
    (SELECT max(dur) FROM work WHERE main AND name = 'RV OnLayout') / 1000000 AS longestGridLayoutMs,
    (SELECT sum(dur) FROM work WHERE main AND name = 'RV CreateView') / 1000000 AS createViewMs,
    (SELECT sum(dur) FROM work WHERE main AND name = 'RV OnBindView') / 1000000 AS bindViewMs,
    (SELECT max(dur) FROM work WHERE thread = 'RenderThread' AND name GLOB 'DrawFrames *') / 1000000 AS longestRenderMs,
    (SELECT coalesce(sum(dur), 0) FROM work WHERE thread = 'RenderThread' AND name = 'shader_compile') / 1000000 AS shaderMs
FROM app_frame f JOIN actual_frame_timeline_slice d USING (display_frame_token)
WHERE d.surface_frame_token IS NULL AND d.dur > 0 AND d.ts + d.dur > f.thumb;
