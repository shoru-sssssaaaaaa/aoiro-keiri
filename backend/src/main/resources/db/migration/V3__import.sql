-- 明細 CSV 取込: 同じ明細の二重取込を防ぐキー
alter table journal_entries add column import_key text;
create unique index journal_entries_import_key_idx on journal_entries (import_key) where import_key is not null and deleted_at is null;

-- 取込時の自動仕訳ルール: 摘要に keyword を含む明細を account / tax_code で仕訳する
create table import_rules (
    id         serial primary key,
    keyword    text not null unique,
    account_id int  not null references accounts (id),
    tax_code   text not null references tax_categories (code),
    partner    text,
    created_at timestamptz not null default now()
);
