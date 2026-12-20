-- 確定申告（所得税）のための情報

-- 売上から差し引かれた源泉徴収税額。決算書では事業主貸にまとめ、翌年には繰り越さない
insert into accounts (code, name, category, statement_line, default_tax_code, sort_order)
values ('192', '源泉所得税', 'ASSET', '事業主貸', 'OUT', 191);

-- 申告者の情報（会社＝事業ごと）。マイナンバーは保存しない
create table tax_filers (
    company_id       int primary key references companies (id),
    name             text        not null default '',
    name_kana        text        not null default '',
    birth_date       date,
    phone            text        not null default '',
    zip_code         text        not null default '',
    address          text        not null default '',
    -- 1月1日の住所（空なら address と同じ）
    jan1_address     text        not null default '',
    business_address text        not null default '',
    occupation       text        not null default '',
    trade_name       text        not null default '',
    -- 所轄の税務署（e-Tax の税務署番号5桁と名称）
    tax_office_code  text        not null default '' check (tax_office_code = '' or tax_office_code ~ '^[0-9]{5}$'),
    tax_office_name  text        not null default '',
    -- e-Tax の利用者識別番号（16桁）
    etax_user_id     text        not null default '' check (etax_user_id = '' or etax_user_id ~ '^[0-9]{16}$'),
    -- 還付金の振込先（RefundAccount の JSON）
    refund_account   jsonb       not null default '{}',
    updated_at       timestamptz not null default now()
);

-- 年分ごとの控除など、決算書の外から入れる数字（IncomeTaxInputs の JSON）
create table income_tax_inputs (
    company_id int         not null references companies (id),
    year       int         not null,
    data       jsonb       not null,
    updated_at timestamptz not null default now(),
    primary key (company_id, year)
);
