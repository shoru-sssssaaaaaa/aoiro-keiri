-- 家事按分ルール。科目全体（keyword が null）か、取引先・摘要・メモに keyword を含む明細だけを対象に、
-- 事業で使う割合を決める。マンション管理費と家賃のように、同じ科目でも割合が違う支払いを分けられる
create table household_rules (
    id             serial primary key,
    name           text          not null,
    account_id     int           not null references accounts (id),
    keyword        text check (keyword is null or length(trim(keyword)) > 0),
    business_ratio numeric(5, 2) not null check (business_ratio >= 0 and business_ratio <= 100),
    -- 割合の根拠: AREA（床面積）/ TIME（使用時間）/ OTHER（その他・手入力）
    basis          text          not null default 'OTHER' check (basis in ('AREA', 'TIME', 'OTHER')),
    basis_business numeric(12, 2) check (basis_business is null or basis_business >= 0),
    basis_total    numeric(12, 2) check (basis_total is null or basis_total > 0),
    memo           text,
    created_at     timestamptz   not null default now()
);
-- 科目全体のルールは1科目に1つ、キーワードは科目内で重複させない
create unique index household_rules_account_all_idx on household_rules (account_id) where keyword is null;
create unique index household_rules_account_keyword_idx on household_rules (account_id, keyword) where keyword is not null;

-- これまでの科目ごとの事業割合を、科目全体のルールとして引き継ぐ
insert into household_rules (name, account_id, business_ratio)
select name, id, business_ratio from accounts where business_ratio is not null and business_ratio < 100 and code <> '511';

alter table accounts drop column business_ratio;
