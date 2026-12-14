-- 勘定科目
create table accounts (
    id               serial primary key,
    code             varchar(10) not null unique,
    name             text        not null,
    category         text        not null check (category in ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    -- 青色申告決算書の記載行（例: 通信費）。null は決算書に直接出ない科目
    statement_line   text,
    default_tax_code text,
    -- 家事按分の事業割合（%）。null は 100%
    business_ratio   numeric(5, 2) check (business_ratio is null or (business_ratio >= 0 and business_ratio <= 100)),
    active           boolean     not null default true,
    sort_order       int         not null default 0
);

-- 消費税区分（税込経理）
create table tax_categories (
    code  text primary key,
    name  text          not null,
    kind  text          not null check (kind in ('SALES', 'PURCHASE', 'NONE')),
    rate  numeric(4, 2) not null default 0
);

alter table accounts
    add constraint accounts_default_tax_fk foreign key (default_tax_code) references tax_categories (code);

-- 仕訳（ヘッダ）。削除は論理削除のみ、訂正・削除の履歴は journal_entry_history に残す
create table journal_entries (
    id                 bigserial primary key,
    entry_date         date        not null,
    description        text        not null default '',
    partner            text,
    -- 相手方の適格請求書発行事業者登録番号（T + 13桁）
    partner_invoice_no varchar(14) check (partner_invoice_no is null or partner_invoice_no ~ '^T[0-9]{13}$'),
    kind               text        not null default 'NORMAL' check (kind in ('NORMAL', 'OPENING', 'HOUSEHOLD', 'DEPRECIATION')),
    version            int         not null default 1,
    deleted_at         timestamptz,
    created_at         timestamptz not null default now(),
    updated_at         timestamptz not null default now()
);
create index journal_entries_date_idx on journal_entries (entry_date);

create table journal_lines (
    id         bigserial primary key,
    entry_id   bigint  not null references journal_entries (id) on delete cascade,
    line_no    int     not null,
    side       char(1) not null check (side in ('D', 'C')),
    account_id int     not null references accounts (id),
    amount     bigint  not null check (amount > 0),
    tax_code   text    not null default 'OUT' references tax_categories (code),
    memo       text,
    unique (entry_id, line_no)
);
create index journal_lines_account_idx on journal_lines (account_id);

create table journal_entry_history (
    id         bigserial primary key,
    entry_id   bigint      not null references journal_entries (id),
    version    int         not null,
    operation  text        not null check (operation in ('CREATE', 'UPDATE', 'DELETE')),
    snapshot   jsonb       not null,
    changed_at timestamptz not null default now()
);
create index journal_entry_history_entry_idx on journal_entry_history (entry_id);

-- 証憑（レシート・請求書）。電子帳簿保存法の検索要件: 取引年月日・金額・取引先
create table receipts (
    id                bigserial primary key,
    entry_id          bigint references journal_entries (id),
    original_filename text        not null,
    content_type      text        not null,
    storage_key       text        not null unique,
    sha256            char(64)    not null,
    size_bytes        bigint      not null,
    transaction_date  date,
    amount            bigint,
    partner           text,
    uploaded_at       timestamptz not null default now()
);
create index receipts_date_idx on receipts (transaction_date);
create index receipts_amount_idx on receipts (amount);
create index receipts_partner_idx on receipts (partner);
create index receipts_entry_idx on receipts (entry_id);

-- 固定資産台帳
create table fixed_assets (
    id             serial primary key,
    name           text          not null,
    account_id     int           not null references accounts (id),
    acquired_on    date          not null,
    service_start  date          not null,
    cost           bigint        not null check (cost > 0),
    useful_life    int           not null check (useful_life > 0),
    method         text          not null default 'STRAIGHT_LINE' check (method in ('STRAIGHT_LINE', 'LUMP_SUM_3Y', 'SMALL_AMOUNT')),
    business_ratio numeric(5, 2) not null default 100,
    disposed_on    date,
    memo           text
);

create table app_settings (
    key   text primary key,
    value text not null
);
