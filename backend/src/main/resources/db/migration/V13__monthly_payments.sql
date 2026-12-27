-- 毎月の支払い（家賃・通信費など）。登録もれを見つけるための目印で、帳簿・税額には影響しない
create table monthly_payments (
    id          serial primary key,
    company_id  int  not null references companies (id),
    name        text not null check (length(trim(name)) > 0),
    account_id  int  not null references accounts (id),
    -- 取引先・品名・メモにこの言葉がある支払いだけを対象にする。null は科目全体
    keyword     text,
    -- 支払日のめやす（31 は月末）。null は月末まで待つ
    due_day     int check (due_day between 1 and 31),
    -- 調べる期間。どちらも月の1日で持つ
    start_month date not null check (extract(day from start_month) = 1),
    end_month   date check (extract(day from end_month) = 1 and end_month >= start_month),
    created_at  timestamptz not null default now()
);
create index monthly_payments_company_idx on monthly_payments (company_id);

-- 「この月は支払いなし」と決めた月
create table monthly_payment_skips (
    payment_id int  not null references monthly_payments (id) on delete cascade,
    month      date not null check (extract(day from month) = 1),
    primary key (payment_id, month)
);
