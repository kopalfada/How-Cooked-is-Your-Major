const fs=require('fs'),t=require('topojson-client');const w=JSON.parse(fs.readFileSync('world-atlas-2.0.2/package/land-10m.json'));
const g=t.feature(w,w.objects.land);const polys=[];for(const f of g.features||[g]){const G=f.geometry;(G.type=='Polygon'?[G.coordinates]:G.coordinates).forEach(p=>polys.push(p))}
fs.writeFileSync('land.json',JSON.stringify(polys));
const Pbf=require('pbf');const M=require('module');
const src=fs.readFileSync('all-the-cities-3.1.0/package/index.js','utf8').replace("__dirname","'./all-the-cities-3.1.0/package'");fs.writeFileSync('cit.js',src);const c=require('./cit.js');
fs.writeFileSync('cities.json',JSON.stringify(c.filter(x=>x.population>3000).map(x=>[x.loc.coordinates[0],x.loc.coordinates[1],x.population])));
console.log(polys.length,c.length)
