create table plant_backfilled (
    id text primary key,
    species text not null,
    nickname text,
    location text not null,
    status text not null check (status in ('Active', 'Archived')),
    substrate text not null check (json_valid(substrate)),
    registered_at text not null
);

insert into plant_backfilled (rowid, id, species, nickname, location, status, substrate, registered_at)
select rowid, id, species, nickname, location, status, substrate,
       coalesce(registered_at, (select min(date) from operation where plant_id = plant.id))
from plant;

create table operation_backfilled (
    id text primary key,
    plant_id text not null references plant_backfilled (id),
    date text not null,
    kind text not null check (kind in ('Care', 'Repot')),
    payload text not null check (json_valid(payload)),
    is_watering integer not null check (is_watering in (0, 1))
);

insert into operation_backfilled (rowid, id, plant_id, date, kind, payload, is_watering)
select rowid, id, plant_id, date, kind, payload,
       coalesce(is_watering, case
           when kind = 'Repot' then 0
           when json_type(payload, '$.actions') = 'array' then exists (
               select 1 from json_each(operation.payload, '$.actions') where value = 'Watered'
           )
       end)
from operation;

create table plant_photo_backfilled (
    id text primary key check (length(id) = 36),
    plant_id text not null references plant_backfilled (id),
    captured_at text not null
);

insert into plant_photo_backfilled (rowid, id, plant_id, captured_at)
select rowid, id, plant_id, captured_at from plant_photo;

create table dormancy_period_backfilled (
    id text not null primary key,
    plant_id text not null references plant_backfilled (id),
    started_day integer not null,
    ended_day integer
) strict;

insert into dormancy_period_backfilled (rowid, id, plant_id, started_day, ended_day)
select rowid, id, plant_id, started_day, ended_day from dormancy_period;

drop table dormancy_period;
drop table plant_photo;
drop table operation;
drop table plant;

alter table plant_backfilled rename to plant;
alter table operation_backfilled rename to operation;
alter table plant_photo_backfilled rename to plant_photo;
alter table dormancy_period_backfilled rename to dormancy_period;

create index operation_plant_date_id_idx on operation (plant_id, date desc, id desc);
create index operation_watering_plant_date_id_idx on operation (plant_id, date desc, id desc) where is_watering = 1;
create index plant_photo_plant_captured_id_idx on plant_photo (plant_id, captured_at desc, id desc);
create index dormancy_period_plant_started_idx on dormancy_period (plant_id, started_day);
