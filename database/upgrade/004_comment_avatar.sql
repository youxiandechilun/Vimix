-- 评论头像使用受控的参考缓存对象，与评论身份及内容一同保存。
ALTER TABLE reference_comment ADD COLUMN author_avatar_object_id BIGINT NULL;
