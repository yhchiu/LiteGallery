-- One Debug MainActivity launch. The first local cover must follow the header.
-- coverBindMs is the second RV bind. This assumes the header is bound exactly once.
-- previewClassMs is a runtime verification event, not a preview publication.
-- longestBinderMs and its start are for a dispatcher worker, not necessarily MediaStore.
-- A traversal can include only the initial progress indicator. Keep it separate
-- from the first RecyclerView layout and the cover frame.
-- Capture the IndexPerf log and gfx, view and FrameTimeline tracks.
-- Milestones are milliseconds from MainActivity.onCreate. Durations are sums
-- across slices before pre-draw. Leave unmatched frames NULL and reject multi-launch traces.
WITH marker AS (
    SELECT l.ts AS thumb, t.upid,
           l.ts - CAST(substr(l.msg, 9, instr(l.msg, ' ') - 9) AS INT) * 1000000 AS origin
    FROM android_logs l JOIN thread t USING (utid)
    WHERE t.is_main_thread AND l.tag = 'IndexPerf' AND l.msg GLOB 'coverMs=*'
), work AS (
    SELECT s.ts, s.dur, s.name, t.name AS thread, t.is_main_thread AS main,
           m.thumb, m.origin, m.upid
    FROM slice s JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid) JOIN marker m USING (upid)
    WHERE s.ts BETWEEN m.origin AND m.thumb AND s.dur > 0
), longest_binder AS (
    SELECT ts - origin AS elapsed, dur FROM work
    WHERE name = 'binder transaction' AND thread GLOB 'DefaultDisp*'
    ORDER BY dur DESC, ts LIMIT 1
), first_traversal AS (
    SELECT ts - origin AS elapsed, dur FROM work
    WHERE main AND name = 'traversal' ORDER BY ts LIMIT 1
), binding AS (
    SELECT min(ts) AS start FROM work
    WHERE main AND name = 'RV OnBindView'
      AND ts > (SELECT min(ts) FROM work WHERE main AND name = 'RV OnBindView')
), after_bind AS (
    -- Only the part between the estimated cover bind and pre-draw.
    SELECT main, thread, name, min(ts + dur, thumb) - max(ts, start) AS ns
    FROM work, binding WHERE ts + dur > start
), scheduling AS (
    SELECT t.utid, t.is_main_thread AS main, s.state, m.thumb - b.start AS span,
           min(s.ts + s.dur, m.thumb) - max(s.ts, b.start) AS ns
    FROM thread_state s JOIN thread t USING (utid) JOIN marker m USING (upid)
    CROSS JOIN binding b
    WHERE (t.is_main_thread OR t.name = 'RenderThread')
      AND s.dur > 0 AND s.ts < m.thumb AND s.ts + s.dur > b.start
), totals AS (
    -- Leave incomplete scheduler coverage NULL rather than counting it as idle time.
    SELECT main,
           sum(CASE WHEN state = 'Running' THEN ns ELSE 0 END) AS running,
           sum(CASE WHEN state IN ('R', 'R+') THEN ns ELSE 0 END) AS queued
    FROM scheduling GROUP BY main, span HAVING count(DISTINCT utid) = 1 AND sum(ns) = span
), cover_frame AS (
    SELECT upid, origin, thumb,
           CAST(substr(name, length('Choreographer#doFrame ') + 1) AS INT) AS token
    FROM work
    WHERE main AND name GLOB 'Choreographer#doFrame [0-9]*' AND ts + dur > thumb
), rendered AS (
    SELECT s.ts + s.dur - f.origin AS elapsed
    FROM slice s JOIN thread_track tt ON tt.id = s.track_id
    JOIN thread t USING (utid) JOIN cover_frame f USING (upid)
    WHERE t.name = 'RenderThread' AND s.name = 'DrawFrames ' || f.token
      AND s.dur > 0 AND s.ts + s.dur > f.thumb
), presented AS (
    SELECT d.ts + d.dur - f.origin AS elapsed
    FROM cover_frame f JOIN actual_frame_timeline_slice a
      ON a.upid = f.upid AND a.surface_frame_token = f.token
    JOIN actual_frame_timeline_slice d ON a.display_frame_token = d.display_frame_token
    WHERE a.layer_name GLOB '*MainActivity#*' AND a.present_type != 'Dropped Frame'
      AND d.surface_frame_token IS NULL AND d.dur > 0 AND d.ts + d.dur > f.thumb
)
SELECT
    (thumb - origin) / 1000000 AS coverMs,
    (SELECT min(ts - origin) FROM work WHERE main AND name = 'RV CreateView') / 1000000 AS firstRowMs,
    (SELECT min(ts - origin) FROM work WHERE name = 'VerifyClass org.iurl.litegallery.IndexPreview') / 1000000 AS previewClassMs,
    (SELECT dur FROM longest_binder) / 1000000 AS longestBinderMs,
    ((SELECT start FROM binding) - origin) / 1000000 AS coverBindMs,
    (SELECT max(dur) FROM work WHERE thread = 'RenderThread' AND name GLOB 'DrawFrames *') / 1000000 AS longestRenderMs,
    (SELECT max(dur) FROM work WHERE main AND name GLOB 'Choreographer#doFrame [0-9]*') / 1000000 AS longestFrameMs,
    (SELECT min(ts - origin) FROM work WHERE thread GLOB 'glide-disk*') / 1000000 AS glideDiskMs,
    (SELECT max(ts + dur - origin) FROM work WHERE thread GLOB 'glide*' AND name = 'decodeBitmap') / 1000000 AS decodedMs,
    (SELECT sum(dur) FROM work WHERE thread GLOB 'glide*' AND name = 'decodeBitmap') / 1000000 AS decodeMs,
    (SELECT sum(dur) FROM work WHERE main AND name = 'RV CreateView') / 1000000 AS createViewMs,
    (SELECT sum(dur) FROM work WHERE main AND name = 'RV OnBindView') / 1000000 AS bindViewMs,
    (SELECT coalesce(sum(min(thumb, ts + dur) - ts), 0) FROM work WHERE main AND name = 'postAndWait') / 1000000 AS renderWaitMs,
    (SELECT coalesce(sum(min(thumb, ts + dur) - ts), 0) FROM work WHERE thread = 'RenderThread' AND name = 'shader_compile') / 1000000 AS shaderMs,
    (SELECT min(elapsed) FROM rendered) / 1000000 AS renderEndMs,
    (SELECT min(elapsed) FROM presented) / 1000000 AS displayMs,
    (SELECT elapsed FROM longest_binder) / 1000000 AS binderStartMs,
    (SELECT elapsed FROM first_traversal) / 1000000 AS firstTraversalStartMs,
    (SELECT elapsed + dur FROM first_traversal) / 1000000 AS firstTraversalEndMs,
    (SELECT min(ts - origin) FROM work WHERE main AND name = 'RV OnLayout') / 1000000 AS firstLayoutMs,
    (SELECT running FROM totals WHERE main) / 1000000 AS bindUiCpuMs,
    (SELECT queued FROM totals WHERE main) / 1000000 AS bindUiQueueMs,
    (SELECT running FROM totals WHERE NOT main) / 1000000 AS bindRenderCpuMs,
    (SELECT queued FROM totals WHERE NOT main) / 1000000 AS bindRenderQueueMs,
    (SELECT sum(ns) FROM after_bind WHERE main AND name = 'postAndWait') / 1000000 AS bindWaitMs,
    (SELECT sum(ns) FROM after_bind WHERE thread = 'RenderThread' AND name = 'shader_compile') / 1000000 AS bindShaderMs,
    (SELECT count(*) FROM after_bind WHERE main AND name = 'postAndWait') AS bindWaitCount,
    (SELECT count(*) FROM after_bind WHERE thread = 'RenderThread' AND name GLOB 'DrawFrames *') AS bindDrawCount,
    (SELECT count(*) FROM after_bind WHERE thread = 'RenderThread' AND name = 'shader_compile') AS bindShaderCount
FROM marker
WHERE (SELECT count(*) FROM marker) = 1;
