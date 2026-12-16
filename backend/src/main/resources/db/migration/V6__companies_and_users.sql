-- 複数の会社（事業）と、ログインするユーザー・権限
create table companies (
    id                     serial primary key,
    name                   text        not null check (length(trim(name)) > 0),
    -- SPECIAL_20(2割特例) / SPECIAL_30(3割特例) / SIMPLIFIED(簡易課税) / GENERAL(本則)
    consumption_tax_method text        not null default 'SPECIAL_20'
        check (consumption_tax_method in ('SPECIAL_20', 'SPECIAL_30', 'SIMPLIFIED', 'GENERAL')),
    created_at             timestamptz not null default now()
);

create table users (
    id             serial primary key,
    -- ログインID（小文字で保存）
    login_id       text        not null unique check (login_id = lower(login_id) and length(login_id) between 1 and 100),
    display_name   text        not null,
    password_hash  text        not null,
    -- システム管理者: 会社の登録、すべての会社とユーザーの管理
    is_super_admin boolean     not null default false,
    active         boolean     not null default true,
    created_at     timestamptz not null default now()
);

-- 会社ごとの権限。ADMIN（会社管理者）/ ACCOUNTANT（経理担当: 経理作業はすべて、ユーザー管理はなし）
create table company_members (
    company_id int         not null references companies (id),
    user_id    int         not null references users (id),
    role       text        not null check (role in ('ADMIN', 'ACCOUNTANT')),
    created_at timestamptz not null default now(),
    primary key (company_id, user_id)
);
create index company_members_user_idx on company_members (user_id);

-- ログインのセッション。トークンそのものは保存せず SHA-256 だけを持つ
create table user_sessions (
    token_hash  char(64) primary key,
    user_id     int         not null references users (id),
    created_at  timestamptz not null default now(),
    expires_at  timestamptz not null
);
create index user_sessions_user_idx on user_sessions (user_id);

-- これまでの帳簿は最初の会社に入れる
insert into companies (name, consumption_tax_method)
select 'わたしの事業', coalesce((select value from app_settings where key = 'consumption_tax_method'), 'SPECIAL_20');
delete from app_settings where key = 'consumption_tax_method';

alter table journal_entries add column company_id int not null default 1 references companies (id);
alter table receipts add column company_id int not null default 1 references companies (id);
alter table fixed_assets add column company_id int not null default 1 references companies (id);
alter table import_rules add column company_id int not null default 1 references companies (id);
alter table household_rules add column company_id int not null default 1 references companies (id);
alter table journal_entries alter column company_id drop default;
alter table receipts alter column company_id drop default;
alter table fixed_assets alter column company_id drop default;
alter table import_rules alter column company_id drop default;
alter table household_rules alter column company_id drop default;

drop index journal_entries_date_idx;
create index journal_entries_company_date_idx on journal_entries (company_id, entry_date);
-- 証憑は同じ会社の仕訳にしかひも付けられないようにする
alter table journal_entries add constraint journal_entries_company_id_key unique (company_id, id);
alter table receipts add constraint receipts_entry_same_company_fk
    foreign key (company_id, entry_id) references journal_entries (company_id, id);
create index receipts_company_idx on receipts (company_id);
create index fixed_assets_company_idx on fixed_assets (company_id);

drop index journal_entries_import_key_idx;
create unique index journal_entries_import_key_idx on journal_entries (company_id, import_key) where import_key is not null;

alter table import_rules drop constraint import_rules_keyword_key;
alter table import_rules add constraint import_rules_company_keyword_key unique (company_id, keyword);

drop index household_rules_account_all_idx;
drop index household_rules_account_keyword_idx;
create unique index household_rules_account_all_idx on household_rules (company_id, account_id) where keyword is null;
create unique index household_rules_account_keyword_idx on household_rules (company_id, account_id, keyword) where keyword is not null;
