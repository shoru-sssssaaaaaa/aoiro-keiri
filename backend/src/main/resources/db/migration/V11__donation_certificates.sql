-- ふるさと納税サイトや自治体が発行する電子的控除証明書（XML）。署名ごと元のまま保存し、e-Tax の送信データに添付する
create table donation_certificates (
    id          bigserial primary key,
    company_id  int         not null references companies (id),
    year        int         not null,
    form_id     text        not null,
    cert_id     text        not null,
    file_name   text        not null,
    xml         text        not null,
    uploaded_at timestamptz not null default now(),
    unique (company_id, year, cert_id)
);
