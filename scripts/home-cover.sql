-- One Debug MainActivity launch. The first local cover must follow the header.
-- coverBindMs is the second RV bind. This assumes the header is bound exactly once.
-- previewClassMs is a runtime verification event, not a preview publication.
-- longestBinderMs includes all binder calls on dispatcher workers.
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
    (SELECT max(dur) FROM work WHERE name = 'binder transaction' AND thread GLOB 'DefaultDisp*') / 1000000 AS longestBinderMs,
    (SELECT min(ts - origin) FROM work WHERE main AND name = 'RV OnBindView' AND ts > (SELECT min(ts) FROM work WHERE main AND name = 'RV OnBindView')) / 1000000 AS coverBindMs,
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
    (SELECT min(elapsed) FROM presented) / 1000000 AS displayMs
FROM marker
WHERE (SELECT count(*) FROM marker) = 1;
