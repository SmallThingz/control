CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value INTEGER NOT NULL);
INSERT OR IGNORE INTO settings VALUES('ttl_seconds',86400);
CREATE TABLE IF NOT EXISTS topics(
 id TEXT PRIMARY KEY, name TEXT UNIQUE NOT NULL, description TEXT NOT NULL,
 created REAL NOT NULL, last_activity REAL NOT NULL, ttl_seconds INTEGER);
CREATE TABLE IF NOT EXISTS messages(
 id INTEGER PRIMARY KEY AUTOINCREMENT, topic_id TEXT NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
 actor TEXT NOT NULL, sender TEXT NOT NULL, request_id TEXT NOT NULL, text TEXT NOT NULL,
 created REAL NOT NULL, UNIQUE(actor,request_id));
CREATE INDEX IF NOT EXISTS messages_topic ON messages(topic_id,id);
CREATE INDEX IF NOT EXISTS messages_topic_created ON messages(topic_id,created);
CREATE TABLE IF NOT EXISTS subscriptions(
 actor TEXT NOT NULL, topic_id TEXT NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
 cursor INTEGER NOT NULL, PRIMARY KEY(actor,topic_id));
CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY, actor TEXT UNIQUE NOT NULL);
CREATE TABLE IF NOT EXISTS delivery_items(
 batch_id TEXT NOT NULL REFERENCES batches(id) ON DELETE CASCADE,
 message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
 PRIMARY KEY(batch_id,message_id));
CREATE TABLE IF NOT EXISTS leases(
 topic_id TEXT PRIMARY KEY REFERENCES topics(id) ON DELETE CASCADE,
 actor TEXT NOT NULL, token TEXT NOT NULL, started REAL NOT NULL, expires REAL NOT NULL);
CREATE TABLE IF NOT EXISTS receipts(
 actor TEXT NOT NULL, request_id TEXT NOT NULL, fingerprint TEXT NOT NULL,
 result TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY(actor,request_id));
CREATE TABLE IF NOT EXISTS lease_clock(
 singleton INTEGER PRIMARY KEY CHECK(singleton=1), boot_id TEXT NOT NULL, last_mono REAL NOT NULL);
CREATE TABLE IF NOT EXISTS lease_yields(
 topic_id TEXT NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
 actor TEXT NOT NULL, boot_id TEXT NOT NULL, started REAL NOT NULL, started_mono REAL NOT NULL,
 PRIMARY KEY(topic_id,actor));
CREATE TABLE IF NOT EXISTS lease_deadlines(
 topic_id TEXT PRIMARY KEY REFERENCES leases(topic_id) ON DELETE CASCADE,
 actor TEXT NOT NULL, token TEXT NOT NULL, boot_id TEXT NOT NULL,
 started_mono REAL NOT NULL, deadline_mono REAL NOT NULL,
 CHECK(deadline_mono > started_mono AND deadline_mono <= started_mono+300));
CREATE TABLE IF NOT EXISTS lease_revisions(
 topic_id TEXT PRIMARY KEY REFERENCES leases(topic_id) ON DELETE CASCADE,
 generation INTEGER NOT NULL CHECK(typeof(generation)='integer' AND generation>0));
CREATE TRIGGER IF NOT EXISTS lease_revision_on_acquire
AFTER INSERT ON leases
BEGIN
 INSERT INTO lease_revisions VALUES(NEW.topic_id,1);
END;
CREATE TRIGGER IF NOT EXISTS lease_revision_on_renew
AFTER UPDATE OF deadline_mono ON lease_deadlines
BEGIN
 UPDATE lease_revisions SET generation=generation+1 WHERE topic_id=NEW.topic_id;
 SELECT RAISE(ABORT,'Lease revision row missing') WHERE changes()!=1;
END;
CREATE TRIGGER IF NOT EXISTS leases_five_minute_insert
BEFORE INSERT ON leases WHEN NEW.expires > NEW.started+300
BEGIN SELECT RAISE(ABORT,'Lease lifetime exceeds five minutes'); END;
CREATE TRIGGER IF NOT EXISTS leases_five_minute_update
BEFORE UPDATE ON leases
WHEN NEW.expires > NEW.started+300 OR NEW.started != OLD.started
 OR NEW.actor != OLD.actor OR NEW.token != OLD.token OR NEW.topic_id != OLD.topic_id
BEGIN SELECT RAISE(ABORT,'Lease lifetime or original owner cannot be reset'); END;
CREATE TRIGGER IF NOT EXISTS lease_deadline_origin_immutable
BEFORE UPDATE ON lease_deadlines
WHEN NEW.started_mono != OLD.started_mono OR NEW.boot_id != OLD.boot_id
 OR NEW.actor != OLD.actor OR NEW.token != OLD.token OR NEW.topic_id != OLD.topic_id
BEGIN SELECT RAISE(ABORT,'Monotonic lease origin cannot be reset'); END;
