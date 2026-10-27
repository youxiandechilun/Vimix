-- 历史移库作品已由素材永久保留，恢复为永久作品；仅恢复仍有同用户素材及文件的记录。
UPDATE final_work w
JOIN asset a ON a.id = w.moved_asset_id AND a.user_id = w.user_id AND a.source_work_id = w.id
LEFT JOIN storage_object o ON o.id = w.object_id AND o.owner_user_id = w.user_id
SET w.status = 'PERMANENT', w.permanent = 1, w.expires_at = NULL, w.purge_at = NULL, w.version = w.version + 1
WHERE w.status = 'MOVED' AND ((w.object_id IS NOT NULL AND a.object_id = w.object_id AND o.id IS NOT NULL)
  OR (w.work_type = 'TEXT' AND w.object_id IS NULL AND w.text_content IS NOT NULL AND a.text_content IS NOT NULL));
