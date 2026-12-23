package app.smallthingz.injector;

interface ISetupGrantService {
    String[] apply(in String[] grants) = 1;
    oneway void cancel() = 2;
    oneway void destroy() = 16777114;
}
