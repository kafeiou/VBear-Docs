alter table T_TAG add column TAG_BLOCK_DOWNLOAD_B boolean default false not null;
update T_CONFIG set CFG_VALUE_C = '73' where CFG_ID_C = 'DB_VERSION';
