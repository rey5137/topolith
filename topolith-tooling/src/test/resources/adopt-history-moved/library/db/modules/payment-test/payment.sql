--liquibase formatted sql
--changeset test:payment
CREATE TABLE payment (id INT PRIMARY KEY);
