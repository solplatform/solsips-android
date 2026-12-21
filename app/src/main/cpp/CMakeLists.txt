cmake_minimum_required(VERSION 3.22.1)
project(xmobile_catalog_dns)

add_library(xmobile_catalog_dns SHARED catalog_dns_hosts.c)

find_library(log-lib log)
target_link_libraries(xmobile_catalog_dns ${log-lib} dl)
