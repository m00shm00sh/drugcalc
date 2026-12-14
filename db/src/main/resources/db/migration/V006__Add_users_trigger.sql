-- Reuse the update timestamp trigger function created by V003.
CREATE TRIGGER users_set_mtime
    BEFORE UPDATE ON users
    FOR EACH ROW
    EXECUTE FUNCTION set_updated_mtime();
