-- 消費税の申告で帳簿の外から入れる数字（ConsumptionTaxInputs の JSON）。基準期間の課税売上高・中間納付など
create table consumption_tax_inputs (
    company_id int         not null references companies (id),
    year       int         not null,
    data       jsonb       not null,
    updated_at timestamptz not null default now(),
    primary key (company_id, year)
);
