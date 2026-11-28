create table dormancy_period_days (
    id text not null primary key,
    plant_id text not null references plant(id),
    started_day integer not null,
    ended_day integer
) strict;

insert into dormancy_period_days (id, plant_id, started_day, ended_day)
select id, plant_id,
       julianday(substr(started_at, 1, 10)) - 2440587.5,
       julianday(substr(ended_at, 1, 10)) - 2440587.5
from dormancy_period;

drop table dormancy_period;
alter table dormancy_period_days rename to dormancy_period;
create index dormancy_period_plant_started_idx on dormancy_period (plant_id, started_day);
