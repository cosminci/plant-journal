create table substrate_component (
    id text primary key check (length(id) = 36),
    name text not null,
    info text,
    status text not null default 'Active' check (status in ('Active', 'Archived'))
);

create table pesticide (
    id text primary key check (length(id) = 36),
    name text not null,
    type text not null check (type in ('Fungicide', 'Insecticide', 'Treatment')),
    info text,
    status text not null default 'Active' check (status in ('Active', 'Archived'))
);

create table plant (
    id text primary key,
    species text not null,
    nickname text,
    location text not null,
    status text not null check (status in ('Active', 'Archived')),
    substrate text not null check (json_valid(substrate)),
    registered_at text not null
);

create table operation (
    id text primary key,
    plant_id text not null references plant (id),
    date text not null,
    kind text not null check (kind in ('Care', 'Repot')),
    payload text not null check (json_valid(payload)),
    is_watering integer not null check (is_watering in (0, 1))
);

create index operation_plant_date_id_idx on operation (plant_id, date desc, id desc);
create index operation_watering_plant_date_id_idx on operation (plant_id, date desc, id desc) where is_watering = 1;

create table substrate_mix (
    id text primary key check (length(id) = 36),
    name text not null,
    notes text,
    substrate text not null check (json_valid(substrate))
);

create table plant_photo (
    id text primary key check (length(id) = 36),
    plant_id text not null references plant (id),
    captured_at text not null
);

create index plant_photo_plant_captured_id_idx on plant_photo (plant_id, captured_at desc, id desc);

create table photo_write_intent (
    key text primary key,
    operation text not null check (operation in ('Add', 'Remove')),
    status text not null default 'Pending' check (status in ('Pending', 'Done')),
    photo_id text check (photo_id is null or length(photo_id) = 36),
    plant_id text,
    captured_at text
);

create table dormancy_period (
    id text not null primary key,
    plant_id text not null references plant (id),
    started_day integer not null,
    ended_day integer
) strict;

create index dormancy_period_plant_started_idx on dormancy_period (plant_id, started_day);
