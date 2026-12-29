-- Diagnostic companion to search-frames.sql for a single video search on a dedicated AVD.
-- The origin is the submit click. Match only the result Activity within the submitting process.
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
), grid AS (
    SELECT min(ts) AS first_bind FROM work WHERE main AND name = 'RV OnBindView'
), decoder AS (
    -- Include every completed decode slice for the grid window, bounds reads and preloads
    -- included. A trace cannot assign a particular slice to the first visible cell.
    SELECT w.* FROM work w CROSS JOIN grid
    WHERE w.ts >= grid.first_bind AND w.thread GLOB 'glide-*' AND w.ts + w.dur <= w.thumb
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
    (f.thumb - f.origin) / 1000000 AS preDrawLogMs,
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
    (SELECT coalesce(sum(dur), 0) FROM work WHERE thread = 'RenderThread' AND name = 'shader_compile') / 1000000 AS shaderMs,
    (SELECT count(*) FROM work WHERE main AND name = 'RV OnBindView') AS binds,
    (SELECT sum(dur) FROM work WHERE main AND name = 'com.google.android.material.chip.Chip'
       AND ts >= (SELECT first_bind FROM grid)) / 1000000 AS chipMs,
    (SELECT count(*) FROM decoder WHERE thread GLOB 'glide-disk-*' AND name = 'decodeBitmap') AS bitmapSlices,
    (SELECT min(ts - origin) FROM decoder WHERE thread GLOB 'glide-disk-*' AND name = 'decodeBitmap') / 1000000 AS bitmapStartMs,
    (SELECT max(ts + dur - origin) FROM decoder WHERE thread GLOB 'glide-disk-*' AND name = 'decodeBitmap') / 1000000 AS bitmapEndMs,
    (SELECT sum(dur) FROM decoder WHERE thread GLOB 'glide-disk-*' AND name = 'decodeBitmap') / 1000000 AS bitmapSumMs,
    (SELECT max(dur) FROM decoder WHERE thread GLOB 'glide-source-*' AND name = 'binder transaction') / 1000000 AS sourceBinderMs,
    -- System-wide emulator codec marker, never assume that it identifies a specific clip.
    (SELECT min(s.ts + s.dur - m.origin) FROM slice s CROSS JOIN marker m
        WHERE s.name GLOB 'CCodecBufferChannel::onWorkDone(c2.android.avc.decoder*'
          AND s.dur > 0 AND s.ts BETWEEN (SELECT first_bind FROM grid) AND m.thumb) / 1000000 AS firstAvcWorkMs,
    (SELECT min(ts+dur-origin) FROM work WHERE main AND name='traversal' AND ts <= (SELECT first_bind FROM grid) AND ts+dur > (SELECT first_bind FROM grid)) / 1000000 AS firstTraversalEndMs
FROM app_frame f JOIN actual_frame_timeline_slice d USING (display_frame_token)
WHERE d.surface_frame_token IS NULL AND d.dur > 0 AND d.ts + d.dur > f.thumb;
