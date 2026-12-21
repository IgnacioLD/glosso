-- Reverse of V9__account_sync.sql. Applied manually (psql -f) when a rollback
-- is needed; the automatic runner only applies up migrations.

drop table if exists glosso.sync_records;
drop table if exists glosso.account_sessions;
