# MonArret

**Live at [monarret.ikeicg.com](https://monarret.ikeicg.com)**

A trip health page for STM bus riders in Montréal. Pick a route and a direction, then a stop and a departure time. MonArret finds that one trip and tells you, in plain language, what is going on with it right now.

It combines what STM's real-time feed states directly with what the system works out by checking live positions against the static schedule and the route geometry. It shows facts, not scores, and it only speaks up when something matters. There is no map. The interface is in English and French.

## Why MonArret

Transit apps are built around maps, routing and trip planning across many agencies, and they do those things very well. A rider who is already at a stop with a specific bus in mind is asking something narrower: *is this trip okay?* Answering it usually means watching a moving dot on a map, or reading an arrival time with no explanation, and working out the rest alone.

MonArret takes that one question, and the rider's trip at their stop as its unit, and answers it in plain sentences: the bus is moving, it has been stopped for 5 minutes, it is running 6 minutes late, it skips your stop, it is not following its scheduled route. **It describes instead of drawing.** It is deliberately narrow: one question and, for now, one agency (STM buses in Montréal). The approach applies to any agency that publishes GTFS and GTFS-realtime data, though each agency's quirks need handling, as STM's did.

## Screenshots

Picking a route, a direction, then a stop and a departure time:

![Picker: route 36 Monk, direction Ouest, stop and departure times](docs/screenshots/picker.png)

The Trip Health page for the picked trip, refreshing about every 20 seconds:

![Trip Health page for a live trip, 3 minutes late, 10 stops away](docs/screenshots/trip-health.png)

## What the page shows

- **Trip status:** live (with the age of the position), cancelled, not tracked yet, signal lost, trip finished, or live data unavailable
- **Your stop:** whether the trip skips the stop you picked
- **Bus progress:** how many stops away the bus is and which stop it is heading to, or that it has already passed, plus "stopped for N min" when the bus has sat in one place for 2 minutes or more
- **Timing:** the scheduled departure next to STM's predicted departure, highlighted only when the bus is about 2 minutes early or 5 or more late
- **Crowding:** how full the bus is, as STM reports it
- **Road:** whether the bus is following its scheduled route

## Architecture

```mermaid
flowchart LR
    rider[Rider's browser] -->|HTTPS| cf[Cloudflare]
    cf -->|HTTPS| nginx[nginx + Angular app]
    nginx -->|/search/ and /trips/| api[Spring Boot API]

    subgraph backend[Backend]
        api -->|trip health| cache[(Caffeine cache<br/>keyed on feed version)]
        cache --> assembler[TripHealthAssembler<br/>pure checks]
        assembler --> store[(ActiveTripStateStore<br/>live trips, in memory)]

        api -->|search| redis[(Redis<br/>search results)]
        redis -->|on a miss| pg[(PostgreSQL + PostGIS<br/>static schedule)]

        poller[StmPoller<br/>two feeds, one loop each] --> engine[LiveStateEngine]
        engine -->|ingests| store
        engine --> factory[ActiveTripStateFactory]
        factory -->|builds trips| pg

        loader[GtfsStaticLoader<br/>daily, zero-downtime swap] --> pg
        loader -.->|clears after a reload| redis
    end

    stm[STM GTFS-realtime API] --> poller
    zip[STM static GTFS zip] --> loader
```

The static schedule is loaded into PostgreSQL and swapped in without downtime. The app checks at startup and every night whether a reload is due, and reloads once the current schedule's validity period has ended. The live feeds are polled every 20 seconds into an in-memory store with one state per running trip, and each request for a page reads that store. The searches behind the picker are answered from a Redis cache and fall back to PostgreSQL.

It runs on a single Linux server with Docker Compose, behind Cloudflare. nginx is the only container reachable from outside, it accepts connections only from Cloudflare's address ranges, and traffic is encrypted on both legs. The production additions are in [compose.prod.yaml](compose.prod.yaml) and [deploy/nginx/tls.conf](deploy/nginx/tls.conf).

## Built with

- **Backend:** Java 21, Spring Boot 4 (MVC API, Reactor for the feed pipeline), PostgreSQL with PostGIS, Redis, Caffeine
- **Frontend:** Angular 22, Transloco (English and French)
- **Delivery:** nginx, Docker Compose, Cloudflare

## Data

Transit data: [Société de transport de Montréal (STM)](https://www.stm.info/en/about/developers), licensed [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

MonArret is an independent project. It is not affiliated with or endorsed by the STM. Data is provided as is, with no guarantee of accuracy.
