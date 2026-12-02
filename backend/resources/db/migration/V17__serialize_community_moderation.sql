-- Serialize activity on a parent item with moderation of that same item.
CREATE OR REPLACE FUNCTION nexora.guard_community_item()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.status <> 'visible' OR NEW.removed_by IS NOT NULL OR NEW.removed_at IS NOT NULL THEN
        RAISE EXCEPTION 'new content must be visible' USING ERRCODE = '23514';
    END IF;
    IF NEW.kind = 'comment' THEN
        PERFORM 1 FROM nexora.community_items p
        WHERE p.id = NEW.parent_id AND p.course_id = NEW.course_id AND p.kind = 'post' AND p.status = 'visible'
        FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'comments attach to visible posts of the same course' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION nexora.guard_community_reaction()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    PERFORM 1 FROM nexora.community_items i
    WHERE i.id = NEW.item_id AND i.course_id = NEW.course_id AND i.status = 'visible'
    FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'removed content accepts no reactions' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION nexora.guard_content_report()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    PERFORM 1 FROM nexora.community_items i
    WHERE i.id = NEW.item_id AND i.course_id = NEW.course_id
      AND i.status = 'visible' AND i.author_id <> NEW.reporter_id
    FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'only visible content of other people can be reported' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
