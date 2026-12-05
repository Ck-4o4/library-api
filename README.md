# library-api

A REST API for a library, built on MySQL with Java and JDBC. It uses the JDK's built-in HTTP server and needs no framework.

## Run it

```sh
# MySQL 8 (or MariaDB) running locally:
mysql -uroot -e "CREATE DATABASE library; CREATE USER 'library'@'localhost' IDENTIFIED BY 'library'; GRANT ALL ON library.* TO 'library'@'localhost';"
sh build.sh
java -cp out:lib/mysql-connector-j-9.1.0.jar library.Tests       # 9 tests (wipes tables)
java -cp out:lib/mysql-connector-j-9.1.0.jar library.ApiServer   # http://localhost:8080
```

To change the connection, set `DB_URL`, `DB_USER` and `DB_PASSWORD`.

```sh
curl -X POST localhost:8080/books -d '{"title":"Clean Code","author":"Robert Martin","isbn":"9780132350884","copies":2}'
curl -X POST localhost:8080/members -d '{"name":"Asha","email":"asha@example.com"}'
curl -X POST localhost:8080/loans -d '{"bookId":1,"memberId":1}'
curl localhost:8080/reports/overdue
```

## Endpoints

| Method | Path | Does |
|---|---|---|
| GET | `/books?q=term` | List or search books |
| GET | `/books/{id}` | One book |
| POST | `/books` | Add a book |
| POST | `/members` | Add a member |
| POST | `/loans` | Issue a book (max 3 per member, 14 days) |
| POST | `/loans/{id}/return` | Return it |
| GET | `/reports/overdue` | Overdue loans (JOIN across 3 tables) |
| GET | `/reports/top-books` | Most borrowed (GROUP BY) |

## Design

- Three normalised tables (`books`, `members`, `loans`) with foreign keys, unique constraints, and indexes on the columns the reports filter by. See `schema.sql`.
- Issuing a book is one transaction. `SELECT ... FOR UPDATE` locks the book row, so two requests can never take the last copy. A test sends 50 threads after 5 copies: exactly 5 succeed, and stock never goes negative.
- Every query uses `PreparedStatement`, so there is no SQL injection. A test tries it.
- Business errors map to HTTP status codes: 400 bad input, 404 not found, 409 conflict.

This started as my console Library Management System (Java and ArrayList), rebuilt on a real database.
